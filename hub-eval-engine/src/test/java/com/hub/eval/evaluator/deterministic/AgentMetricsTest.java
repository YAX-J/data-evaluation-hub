package com.hub.eval.evaluator.deterministic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.model.DataSample;
import com.hub.core.spi.eval.PointwiseEvaluator;
import com.hub.core.vo.eval.MetricScore;
import com.hub.core.vo.sut.PredictionResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 验证开源 Agent 工具调用准确率与步数效率确定性指标的正常、空值、契约与死循环边界。
 */
class AgentMetricsTest {

    /** 被测确定性指标工厂。 */
    private final AgentMetrics metrics = new AgentMetrics();

    /** 验证 set_f1、subsequence、exact_sequence 及 OpenAI 嵌套 function 轨迹解析。 */
    @Test
    void evaluatesToolSelectionModesAndOpenAiFunctionTraces() {
        PointwiseEvaluator evaluator = metrics.agentToolAccuracy();
        var sample = sample(Map.of("expectedTools", List.of("search", "summarize")));
        var openAiTrace = List.<Map<String, Object>>of(
                Map.of("type", "function", "function", Map.of("name", "search", "arguments", "{\"q\":\"hub\"}")),
                Map.of("name", "rerank", "arguments", Map.of("topK", 3)),
                Map.of("name", "summarize", "arguments", "{}"));
        var prediction = prediction(openAiTrace);

        MetricScore setF1 = evaluator.evaluate(sample, prediction, context(Map.of("matchMode", "set_f1")));
        assertThat(setF1.getScore()).isCloseTo(0.8, within(1e-9));
        assertThat(setF1.isPassed()).isFalse();

        var reversedTrace = List.<Map<String, Object>>of(
                Map.of("name", "summarize"),
                Map.of("name", "search"));
        assertThat(evaluator.evaluate(
                sample, prediction(reversedTrace), context(Map.of("matchMode", "set_f1"))).getScore())
                .isEqualTo(1.0);
        MetricScore subseqReversed = evaluator.evaluate(
                sample, prediction(reversedTrace), context(Map.of("matchMode", "subsequence")));
        assertThat(subseqReversed.getScore()).isCloseTo(0.5, within(1e-9));
        assertThat(subseqReversed.isPassed()).isFalse();

        MetricScore exactFail = evaluator.evaluate(sample, prediction, context(Map.of("matchMode", "exact_sequence")));
        assertThat(exactFail.getScore()).isZero();
        assertThat(exactFail.isPassed()).isFalse();

        var exactTrace = List.<Map<String, Object>>of(
                Map.of("tool", "search"),
                Map.of("tool", "summarize"));
        MetricScore exactPass = evaluator.evaluate(
                sample, prediction(exactTrace), context(Map.of("matchMode", "exact_sequence")));
        assertThat(exactPass.getScore()).isEqualTo(1.0);
        assertThat(exactPass.isPassed()).isTrue();
    }

    /** 验证预期零工具调用、空轨迹以及参数 JSON Schema 离线契约校验。 */
    @Test
    void validatesToolArgumentsAndEmptyExpectedToolBoundaries() {
        PointwiseEvaluator evaluator = metrics.agentToolAccuracy();
        var noToolSample = sample(Map.of("expectedTools", List.of()));
        assertThat(evaluator.evaluate(noToolSample, prediction(List.of()), context(Map.of())).getScore())
                .isEqualTo(1.0);
        assertThat(evaluator.evaluate(
                noToolSample, prediction(List.of(Map.of("name", "unexpected"))), context(Map.of())).getScore())
                .isZero();
        assertThat(evaluator.evaluate(
                sample(Map.of("expectedTools", List.of("lookup"))), prediction(List.of()), context(Map.of())).getScore())
                .isZero();

        var schemaSample = sample(Map.of(
                "expectedTools", List.of(Map.of(
                        "name", "lookup",
                        "schema", Map.of(
                                "type", "object",
                                "required", List.of("id"),
                                "properties", Map.of("id", Map.of("type", "integer")))))));

        MetricScore validArgs = evaluator.evaluate(
                schemaSample,
                prediction(List.of(Map.of("name", "lookup", "arguments", "{\"id\":42}"))),
                context(Map.of("validateArgs", true)));
        assertThat(validArgs.getScore()).isEqualTo(1.0);
        assertThat(validArgs.isPassed()).isTrue();

        MetricScore invalidArgs = evaluator.evaluate(
                schemaSample,
                prediction(List.of(Map.of("name", "lookup", "arguments", "{\"id\":\"bad\"}"))),
                context(Map.of("validateArgs", true)));
        assertThat(invalidArgs.getScore()).isZero();
        assertThat(invalidArgs.isPassed()).isFalse();

        var restrictedRefSample = sample(Map.of(
                "expectedTools", List.of(Map.of(
                        "name", "lookup",
                        "schema", Map.of("$ref", "https://fixture.invalid/schema.json")))));
        assertThatThrownBy(() -> evaluator.evaluate(
                restrictedRefSample,
                prediction(List.of(Map.of("name", "lookup", "arguments", "{}"))),
                context(Map.of("validateArgs", true))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("METRIC_SCHEMA_INVALID");

        assertThatThrownBy(() -> evaluator.evaluate(
                noToolSample, prediction(List.of()), context(Map.of("matchMode", "invalid"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("METRIC_CONFIG_INVALID");
    }

    /** 验证步数预算线性衰减、连续重复调用死循环扣分与错误步骤惩罚。 */
    @Test
    void penalizesStepOverrunDuplicateLoopsAndErrorSteps() {
        PointwiseEvaluator evaluator = metrics.agentStepEfficiency();
        var input = sample(Map.of("prompt", "solve"));

        MetricScore clean = evaluator.evaluate(
                input,
                prediction(List.of(
                        Map.of("name", "search", "arguments", Map.of("q", "a")),
                        Map.of("name", "read", "arguments", Map.of("id", 1)))),
                context(Map.of("maxSteps", 4)));
        assertThat(clean.getScore()).isEqualTo(1.0);
        assertThat(clean.getRawScore()).isEqualTo(2.0);
        assertThat(clean.isPassed()).isTrue();

        MetricScore loopedAndErrored = evaluator.evaluate(
                input,
                prediction(List.of(
                        Map.of("name", "search", "arguments", "{\"b\":1,\"a\":2}"),
                        Map.of("name", "search", "arguments", Map.of("a", 2, "b", 1)),
                        Map.of("name", "write", "arguments", "{}", "status", "error"))),
                context(Map.of("maxSteps", 4, "maxConsecutiveRepeats", 1, "errorPenalty", 0.15)));
        assertThat(loopedAndErrored.getScore()).isCloseTo(0.35, within(1e-9));
        assertThat(loopedAndErrored.isPassed()).isFalse();

        MetricScore overrun = evaluator.evaluate(
                input,
                prediction(List.of(
                        Map.of("name", "s1"),
                        Map.of("name", "s2"),
                        Map.of("name", "s3"),
                        Map.of("name", "s4"))),
                context(Map.of("maxSteps", 2)));
        assertThat(overrun.getScore()).isCloseTo(0.5, within(1e-9));
        assertThat(overrun.isPassed()).isFalse();

        assertThat(evaluator.evaluate(input, prediction(List.of()), context(Map.of())).getScore()).isEqualTo(1.0);
        assertThatThrownBy(() -> evaluator.evaluate(input, prediction(List.of()), context(Map.of("maxSteps", 0))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("METRIC_CONFIG_INVALID");
    }

    /**
     * 构造测试样本。
     *
     * @param payload 样本载荷。
     * @return 不可变样本。
     */
    private static DataSample sample(Map<String, Object> payload) {
        return new DataSample("sample-1", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), payload);
    }

    /**
     * 构造携带指定工具轨迹的预测快照。
     *
     * @param trace 工具轨迹列表。
     * @return 预测快照。
     */
    private static PredictionResult prediction(List<Map<String, Object>> trace) {
        return new PredictionResult("sample-1", "sha-1", Map.of("text", "done"), 10L, null, 12L, 8L, trace);
    }

    /**
     * 构造单点评测上下文。
     *
     * @param params 指标参数。
     * @return 评测上下文。
     */
    private static EvaluationContext context(Map<String, Object> params) {
        return new EvaluationContext("project-1", "task-1", "suite-1", params);
    }
}
