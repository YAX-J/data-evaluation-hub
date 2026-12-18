package com.hub.eval.evaluator;

import com.hub.core.bo.eval.TaskTemplateSnapshot;
import com.hub.core.enums.AnswerExtractor;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.model.DataSample;
import com.hub.core.spi.eval.PointwiseEvaluator;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.eval.evaluator.benchmark.BenchmarkSamples;
import com.hub.eval.evaluator.judge.JudgeEvaluators.MeteredJudge;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.service.registry.RuntimePluginCatalog;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 对已发布套件绑定的预测执行独立评判，分析结果和缓存职责分离。 */
@Component
@Profile("middleware")
@RequiredArgsConstructor
public class SuiteScoring {

    /** 套件持久化。 */
    private final EvaluationStore store;

    /** 评判器运行时目录。 */
    private final RuntimePluginCatalog catalog;

    /** Benchmark 字段语义。 */
    private final BenchmarkSamples benchmarks;

    /**
     * 创建一次固定套件及其评判器的绑定。
     *
     * @param project 项目。
     * @param suite 套件标识。
     * @param task 聚合任务标识。
     * @return 单次运行计划。
     */
    public RunScoring prepare(String project, String suite, String task) {
        var view = store.suite(project, suite);
        String benchmark = String.valueOf(view.getConfig().getOrDefault("benchmark", "native"));
        var evaluators = new LinkedHashMap<PointwiseEvaluator, EvaluationContext>();
        for (var binding : store.bindings(project, suite)) {
            if (catalog.evaluator(binding.getId(), binding.getVersion()) instanceof PointwiseEvaluator evaluator) {
                evaluators.put(evaluator, new EvaluationContext(project, task, suite, binding.getParameters()));
            }
        }
        var plan = new RunScoring(benchmark, Map.copyOf(evaluators));
        plan.template = store.template(view.getConfig());
        plan.mode = view.getConfig().getOrDefault("requiredCapabilities", List.of()).toString();
        plan.sources = store.sourceTasks(project, task);
        return plan;
    }

    /** 已冻结套件的一次评测计划。 */
    @RequiredArgsConstructor
    public final class RunScoring {

        /** Benchmark 名称。 */
        private final String benchmark;

        /** 旧套件未保存快照。 */
        private TaskTemplateSnapshot template;

        /** 重评时按被测登记选择原始子任务。 */
        private Map<String, String> sources = Map.of();

        /** 有序能力模式。 */
        private String mode = "[]";

        /**
         * 读取重评来源，缺少目标映射时阻止回退实时请求。
         *
         * @param target 被测登记。
         * @return 源任务或普通任务的空值。
         */
        public String source(String target) {
            if (!sources.isEmpty() && !sources.containsKey(target)) {
                throw new IllegalStateException("缺少目标预测快照");
            }
            return sources.get(target);
        }

        /**
         * 获取缓存隔离维度。
         *
         * @return 能力模式。
         */
        public String mode() {
            return mode;
        }

        /** 点式指标及其独立的运行参数。 */
        private final Map<PointwiseEvaluator, EvaluationContext> evaluators;

        /**
         * 为评判准备参考答案和原始题面。
         *
         * @param sample 数据版本中的样本。
         * @return 规范化的评判样本。
         */
        public DataSample adapt(DataSample sample) {
            var adapted = template == null ? benchmarks.adapt(sample, benchmark) : benchmarks.render(sample, template);
            if (benchmark.equals("retrieval")) {
                int depth = ((Number) adapted.getPayload().get("topK")).intValue();
                for (var context : evaluators.values()) {
                    Object cutoff = context.getParameters().getOrDefault("k", 10);
                    if (!(cutoff instanceof Number limit) || limit.doubleValue() != limit.intValue()
                            || limit.intValue() < 1 || limit.intValue() > depth) {
                        throw new IllegalArgumentException("评分截断值必须为正整数且不能超过请求检索深度");
                    }
                }
            }
            return adapted;
        }

        /**
         * 构建不含参考答案及隐藏测试的 SUT 输入。
         *
         * @param sample 评判侧样本。
         * @return 可发送的模型输入。
         */
        public DataSample input(DataSample sample) {
            return template == null ? benchmarks.input(sample, benchmark) : benchmarks.project(sample, template);
        }

        /**
         * 计算已登记评分。失败指标保留安全原因并让其他评分继续。
         *
         * @param result 推理结果。
         * @param sample 保留金标的评判样本。
         */
        public void score(InferenceSampleOutcome result, DataSample sample) {
            result.setSample(sample);
            var prediction = result.getPrediction();
            if (prediction == null) {
                return;
            }
            for (var metric : evaluators.entrySet()) {
                var evaluator = metric.getKey();
                try {
                    var prepared = requiresNormalization(evaluator.id()) ? normalize(prediction) : prediction;
                    var score = evaluator instanceof MeteredJudge judge
                            ? judge.evaluateMetered(sample, prepared, metric.getValue(), result)
                            : evaluator.evaluate(sample, prepared, metric.getValue());
                    result.getMetrics().put(evaluator.id(), score);
                } catch (RuntimeException exception) {
                    String failure = "EVALUATOR_FAILED";
                    if (exception instanceof IllegalArgumentException) {
                        failure = switch (String.valueOf(exception.getMessage())) {
                            case "METRIC_INPUT_TOO_LONG" -> "METRIC_INPUT_TOO_LONG";
                            case "METRIC_SCHEMA_INVALID" -> "METRIC_SCHEMA_INVALID";
                            case "METRIC_EXTRACTION_FAILED" -> "METRIC_EXTRACTION_FAILED";
                            default -> "METRIC_CONFIG_INVALID";
                        };
                    }
                    result.getMetricFailures().put(evaluator.id(), failure);
                }
            }
        }

        /**
         * 结构化引用评判依赖完整响应字段，不能被单值答案提取覆盖。
         *
         * @param metricId 运行时指标标识。
         * @return 是否执行答案规范化。
         */
        private boolean requiresNormalization(String metricId) {
            return metricId.startsWith("hub.metric.")
                    && !metricId.startsWith("hub.metric.agent-")
                    && !metricId.equals("hub.metric.grounded-citation")
                    && !metricId.equals("hub.metric.stellar-citation");
        }

        /**
         * 为确定性基准指标规范答案形式。
         *
         * @param source 模型原始预测。
         * @return 仅用于比较的预测。
         */
        private PredictionResult normalize(PredictionResult source) {
            if (template != null && !template.getSource().startsWith("builtin/")
                    && template.getExtractor() != AnswerExtractor.PASSTHROUGH) {
                var value = benchmarks.extract(source.getOutput(), template);
                if (value == null) {
                    throw new IllegalArgumentException("METRIC_EXTRACTION_FAILED");
                }
                return new PredictionResult(source.getSampleId(), source.getSutVersion(),
                        Map.of("value", value), source.getLatencyMs(), source.getTtftMs(), source.getInputTokens(),
                        source.getOutputTokens(), source.getTrace(), source.getTpotMs(), source.getUsageComplete());
            }
            if (benchmark.equals("native")) {
                return source;
            }
            Map<String, Object> output;
            if (benchmark.equals("retrieval")) {
                output = Map.of("value", benchmarks.answer(source.getOutput().get("value"), benchmark));
            } else {
                output = new LinkedHashMap<>(source.getOutput());
                for (String key : List.of("text", "value")) {
                    if (output.containsKey(key)) {
                        output.put(key, benchmarks.answer(output.get(key), benchmark));
                    }
                }
            }
            return new PredictionResult(source.getSampleId(), source.getSutVersion(), output, source.getLatencyMs(),
                    source.getTtftMs(), source.getInputTokens(), source.getOutputTokens(), source.getTrace(),
                    source.getTpotMs(), source.getUsageComplete());
        }
    }
}
