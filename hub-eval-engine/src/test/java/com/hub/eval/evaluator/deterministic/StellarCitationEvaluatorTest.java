package com.hub.eval.evaluator.deterministic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.model.DataSample;
import com.hub.core.vo.eval.EvalSuiteVO;
import com.hub.core.vo.eval.MetricScore;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.eval.evaluator.SuiteScoring;
import com.hub.eval.evaluator.benchmark.BenchmarkSamples;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.service.registry.RuntimePluginCatalog;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** 用合成题验证正文核验规则，真实独立留出题仅用于回放。 */
class StellarCitationEvaluatorTest {

    /** 测试使用的原句和版本。 */
    private static final Map<String, Object> SOURCE = Map.of(
            "kind", "post", "id", 7, "version", "v1", "quotes", List.of("甲句", "乙句"));

    /** 同一来源包含两条必须覆盖的证据。 */
    private static final Map<String, Object> GOLD = Map.of("answerable", true, "sources", List.of(SOURCE));

    /** 返回的候选片段。 */
    private static final Map<String, Object> PART = Map.of("kind", "post", "postId", "7", "snippet", "甲句和乙句");

    /** 独立的单点评判器。 */
    private final StellarCitationEvaluator metric = new StellarCitationEvaluator();

    /** 正常分段引用、排版空白、显式版本及严格版本参数。 */
    @Test
    void checksAllAnchorsAndVersionPolicy() {
        var output = answer("甲 句 [1]\n\n乙句 [1]", PART);
        assertThat(evaluate(GOLD, output, Map.of()).isPassed()).isTrue();
        assertThat(evaluate(GOLD, output, Map.of("ignoreWhitespace", false)).isPassed()).isFalse();
        var strict = Map.<String, Object>of("requireSourceVersion", true);
        assertThat(evaluate(GOLD, output, strict).getReason()).contains("版本");
        var versioned = new HashMap<>(PART);
        versioned.put("version", "v1");
        assertThat(evaluate(GOLD, answer("甲句和乙句 [1]", versioned), strict).getScore()).isEqualTo(1);
        versioned.put("version", "v2");
        assertThat(evaluate(GOLD, answer("甲句和乙句 [1]", versioned), Map.of()).getReason()).contains("版本");
    }

    /** 数据分片规范化产生的科学计数法、浮点整数与原编号等价，小数不得截断。 */
    @Test
    void comparesCanonicalNumericIdsWithoutTruncation() {
        var part = new HashMap<>(PART);
        var source = new HashMap<>(SOURCE);
        part.put("postId", 20);
        for (Number id : List.of(20.0, new java.math.BigDecimal("2E+1"))) {
            source.put("id", id);
            var gold = Map.<String, Object>of("answerable", true, "sources", List.of(source));
            assertThat(evaluate(gold, answer("甲句和乙句 [1]", part), Map.of()).isPassed()).isTrue();
        }
        part.put("postId", 7.5);
        reject(answer("甲句和乙句 [1]", part), "指定文章");
    }

    /** 非法编号、错文、错号、缺片段、非原句、部分回答和空值均有独立失败原因。 */
    @Test
    void rejectsUnverifiableAnswers() {
        for (String text : List.of("甲句", "甲句[1]", "甲句 [0]", "甲句 [99999999999999]", "甲句 [1] [1]")) {
            reject(answer(text, PART), "编号");
        }
        reject(answer("甲句 [99]", PART), "越界");
        reject(answer("甲句 [1]", Map.of("kind", "note")), "类型");
        reject(answer("甲句 [1]", Map.of("kind", "post", "postId", 8, "snippet", "甲句")), "指定文章");
        reject(answer("杜撰内容 [1]", PART), "原句");
        reject(answer("甲句 [1]", PART), "覆盖");
        var output = new HashMap<>(answer("甲句 [1]", PART));
        output.put("citations", List.of());
        reject(output, "缺少");
        output.put("answer", null);
        reject(output, "为空");
        reject(Map.of("answer", "拒答", "doneReason", "refused", "evidenceSufficient", false), "误拒");
    }

    /** 同一字句在不同文章中出现时，各篇的证据必须分别引用。 */
    @Test
    void bindsEvidenceToIndividualSources() {
        var other = new HashMap<>(SOURCE);
        other.put("id", 8);
        var gold = Map.<String, Object>of("answerable", true, "sources", List.of(SOURCE, other));
        var output = new HashMap<>(answer("甲句和乙句 [1]", PART));
        assertThat(evaluate(gold, output, Map.of()).getReason()).contains("覆盖");
        var second = new HashMap<>(PART);
        second.put("postId", 8);
        output.put("citations", List.of(PART, second));
        output.put("answer", "甲句和乙句 [1]\n\n甲句和乙句 [2]");
        assertThat(evaluate(gold, output, Map.of()).isPassed()).isTrue();
    }

    /** 拒答允许检索候选，不允许追加断言或返回作答状态。 */
    @Test
    void checksRefusalBodyAndState() {
        var gold = Map.<String, Object>of("answerable", false, "refusals", List.of("没有依据。"));
        var output = new HashMap<>(answer("没有依据。", PART));
        assertThat(evaluate(gold, output, Map.of()).getReason()).contains("应拒答");
        output.put("doneReason", "refused");
        output.put("evidenceSufficient", false);
        assertThat(evaluate(gold, output, Map.of()).isPassed()).isTrue();
        output.put("answer", "没有依据。实际为 42。");
        assertThat(evaluate(gold, output, Map.of()).getReason()).contains("夹带");
    }

    /** 坏参数和空金标属于评判失败，不能获得通过分。 */
    @Test
    void rejectsInvalidGradingInputs() {
        var output = answer("甲句和乙句 [1]", PART);
        assertThatThrownBy(() -> evaluate(Map.of(), output, Map.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evaluate(Map.of("answerable", true, "sources", List.of()), output, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evaluate(GOLD, output, Map.of("ignoreWhitespace", "false")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evaluate(GOLD, output, Map.of("other", true)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** 冻结双指标通过运行时目录执行。错号仍可通过结构校验，但在 Hub 内有零分和原因。 */
    @Test
    void scoresInvalidIndexInFrozenSuite() {
        try (var spring = new AnnotationConfigApplicationContext(ObjectiveMetrics.class, StellarCitationEvaluator.class)) {
            var catalog = new RuntimePluginCatalog(spring);
            assertThat(catalog.list()).anyMatch(plugin -> plugin.getPluginId().equals(metric.id()));
            var store = mock(EvaluationStore.class);
            var schema = "hub.metric.json-schema";
            var view = mock(EvalSuiteVO.class);
            when(view.getConfig()).thenReturn(Map.of("benchmark", "native"));
            when(store.suite("project", "suite")).thenReturn(view);
            when(store.bindings("project", "suite")).thenReturn(List.of(
                    new EvalMetricBinding(schema, schema, "1.0.0", Map.of()),
                    new EvalMetricBinding(metric.id(), metric.id(), "1.0.0", Map.of("ignoreWhitespace", true))));
            var run = new SuiteScoring(store, catalog, new BenchmarkSamples()).prepare("project", "suite", "task");
            var sample = run.adapt(sample(Map.of("gold", GOLD, "prompt", "问题", "topK", 5,
                    "reference", Map.of("type", "object", "required", List.of("answer", "citations")))));
            var input = run.input(sample);
            assertThat(input.getPayload()).containsOnlyKeys("prompt", "topK");
            var result = new InferenceSampleOutcome(input, "hash", prediction(answer("甲句 [99]", PART)), null, 0L);
            run.score(result, sample);
            assertThat(result.getMetricFailures()).isEmpty();
            assertThat(result.getMetrics().get(schema).getScore()).isEqualTo(1);
            assertThat(result.getMetrics().get(metric.id()).getScore()).isZero();
            assertThat(result.getMetrics().get(metric.id()).getReason()).contains("越界");
        }
    }

    /**
     * 读取独立留出题对应的 S4 导入文件，验证两份真实历史任务，禁止将题面复制到测试资源。
     *
     * @throws Exception 归档缺失或格式错误。
     */
    @Test
    @EnabledIfSystemProperty(named = "stellar.citationDataset", matches = ".+")
    void replaysBothHistoricalExports() throws Exception {
        var json = new ObjectMapper();
        var type = new TypeReference<Map<String, Object>>() {};
        var inputs = new HashMap<String, DataSample>();
        for (String line : Files.readAllLines(Path.of(System.getProperty("stellar.citationDataset")))) {
            var data = json.readValue(line, type);
            inputs.put(data.get("id").toString(), sample(data));
        }
        assertThat(inputs).hasSize(16);
        for (String name : List.of("20261211-134331-44e9b733", "reusable-20261211-134743")) {
            var pending = new HashMap<>(inputs);
            var dir = Path.of(System.getProperty("stellar.replayRoot"), name);
            for (String line : Files.readAllLines(dir.resolve("predictions.jsonl"))) {
                var row = json.readTree(line);
                String id = row.required("sampleId").asText();
                var output = json.convertValue(row.required("prediction").required("output"), type);
                var result = metric.evaluate(pending.remove(id), prediction(output),
                        new EvaluationContext("project", "task", "suite", Map.of()));
                assertThat(result.getScore()).as("%s %s %s", name, id, result.getReason()).isEqualTo(1);
            }
            assertThat(pending).isEmpty();
        }
    }

    /**
     * 核对安全失败原因。
     *
     * @param output 受控错误预测。
     * @param reason 预期原因关键字。
     */
    private void reject(Map<String, Object> output, String reason) {
        var score = evaluate(GOLD, output, Map.of());
        assertThat(score.getScore()).isZero();
        assertThat(score.isPassed()).isFalse();
        assertThat(score.getReason()).contains(reason).doesNotContain("杜撰内容", "甲句");
    }

    /**
     * 使用指定规则评分。
     *
     * @param gold 评判专用依据。
     * @param output 模型输出。
     * @param config 指标参数。
     * @return 单题分数。
     */
    private MetricScore evaluate(Map<String, Object> gold, Map<String, Object> output, Map<String, Object> config) {
        return metric.evaluate(sample(Map.of("gold", gold)), prediction(output),
                new EvaluationContext("project", "task", "suite", config));
    }

    /**
     * 构建测试样本。
     *
     * @param payload 样本字段。
     * @return 评测样本。
     */
    private DataSample sample(Map<String, Object> payload) {
        return new DataSample("sample", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), payload);
    }

    /**
     * 构建测试预测。
     *
     * @param output 模型输出。
     * @return 预测快照。
     */
    private PredictionResult prediction(Map<String, Object> output) {
        return PredictionResult.builder().sampleId("sample").sutVersion("v1").output(output).trace(List.of()).build();
    }

    /**
     * 构造单个候选片段的作答结果。
     *
     * @param text 正文。
     * @param part 候选片段。
     * @return 预测字段。
     */
    private Map<String, Object> answer(String text, Map<String, Object> part) {
        return Map.of("answer", text, "citations", List.of(part), "doneReason", "stop", "evidenceSufficient", true);
    }
}
