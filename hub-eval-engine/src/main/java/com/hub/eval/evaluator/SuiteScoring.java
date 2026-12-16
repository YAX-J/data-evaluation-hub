package com.hub.eval.evaluator;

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
        return new RunScoring(benchmark, Map.copyOf(evaluators));
    }

    /** 已冻结套件的一次评测计划。 */
    @RequiredArgsConstructor
    public final class RunScoring {

        /** Benchmark 名称。 */
        private final String benchmark;

        /** 点式指标及其独立的运行参数。 */
        private final Map<PointwiseEvaluator, EvaluationContext> evaluators;

        /**
         * 为评判准备参考答案和原始题面。
         *
         * @param sample 数据版本中的样本。
         * @return 规范化的评判样本。
         */
        public DataSample adapt(DataSample sample) {
            var adapted = benchmarks.adapt(sample, benchmark);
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
            return benchmarks.input(sample, benchmark);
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
                    var prepared = evaluator.id().startsWith("hub.metric.") ? normalize(prediction) : prediction;
                    var score = evaluator instanceof MeteredJudge judge
                            ? judge.evaluateMetered(sample, prepared, metric.getValue(), result)
                            : evaluator.evaluate(sample, prepared, metric.getValue());
                    result.getMetrics().put(evaluator.id(), score);
                } catch (RuntimeException exception) {
                    result.getMetricFailures().put(evaluator.id(), "EVALUATOR_FAILED");
                }
            }
        }

        /**
         * 为确定性基准指标规范答案形式。
         *
         * @param source 模型原始预测。
         * @return 仅用于比较的预测。
         */
        private PredictionResult normalize(PredictionResult source) {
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
