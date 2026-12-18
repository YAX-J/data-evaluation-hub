package com.hub.eval.evaluator.deterministic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.model.DataSample;
import com.hub.core.spi.eval.PointwiseEvaluator;
import com.hub.core.vo.sut.PredictionResult;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 使用可手算夹具验证文本、分类、排名及结构规则。 */
class ObjectiveMetricsTest {

    /** 独立客观规则实例。 */
    private final ObjectiveMetrics metrics = new ObjectiveMetrics();

    /** 验证文本计算、重复计数、Unicode 和空值边界。 */
    @Test
    void comparesTextWithDeterministicPrecision() {
        assertThat(score(metrics.exactMatch(), "  Ａ  ", "A", Map.of())).isEqualTo(1);
        assertThat(score(metrics.tokenF1(), "alpha beta beta", "alpha beta", Map.of())).isCloseTo(0.8, within(1e-9));
        assertThat(score(metrics.bleu(), "alpha beta", "alpha beta", Map.of())).isEqualTo(1);
        assertThat(score(metrics.rouge(), "one  two", "one three two", Map.of())).isCloseTo(0.8, within(1e-9));
        assertThat(score(metrics.regex(), "ABC-42", "ignored", Map.of("pattern", "[A-Z]{3}-[0-9]+"))).isEqualTo(1);
        assertThat(score(metrics.regex(), "XYZ", "ignored", Map.of("pattern", "[0-9]+"))).isZero();
    }

    /** 验证可解释的标签集合和排名公式。 */
    @Test
    void comparesClassificationAndRanking() {
        var predicted = List.of("a", "c");
        var expected = List.of("a", "b", "d");
        assertThat(score(metrics.precision(), predicted, expected, Map.of())).isCloseTo(0.5, within(1e-9));
        assertThat(score(metrics.recall(), predicted, expected, Map.of())).isCloseTo(1.0 / 3, within(1e-9));
        assertThat(score(metrics.f1(), predicted, expected, Map.of())).isCloseTo(0.4, within(1e-9));
        assertThat(score(metrics.accuracy(), "a", "b", Map.of())).isZero();
        assertThat(score(metrics.recallAtK(), List.of("a", "a", "b"), expected, Map.of("k", 2)))
                .isCloseTo(1.0 / 3, within(1e-9));
        assertThat(score(metrics.mrr(), List.of("x", "a"), expected, Map.of("k", 2))).isEqualTo(0.5);
        assertThatThrownBy(() -> score(metrics.ndcg(), predicted, expected, Map.of("gain", "invalid")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(score(metrics.ndcg(), List.of("b", "a"), Map.of("a", 2, "b", 1), Map.of("k", 2)))
                .isCloseTo((1 + 3 / (Math.log(3) / Math.log(2))) / (3 + 1 / (Math.log(3) / Math.log(2))), within(1e-9));
    }

    /** 验证 JSON Schema 和外部引用关闭。 */
    @Test
    void validatesJsonWithoutResolvingExternalReferences() {
        var schema = Map.of("type", "object", "required", List.of("x"), "properties", Map.of("x", Map.of("type", "integer")));
        assertThat(score(metrics.schemaValidity(), "{\"x\":42}", schema, Map.of())).isEqualTo(1);
        assertThat(score(metrics.schemaValidity(), "{\"x\":null}", schema, Map.of())).isZero();
        assertThat(score(metrics.schemaValidity(), "{\"x\":42} false", schema, Map.of())).isZero();
        assertThatThrownBy(() -> score(metrics.schemaValidity(), "{}", Map.of("$ref", "https://fixture.invalid"), Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 运行标准 Pointwise SPI。
     *
     * @param evaluator 指标。
     * @param value 模型结果。
     * @param reference 参考输出。
     * @param parameters 指标配置。
     * @return 分值。
     */
    private double score(PointwiseEvaluator evaluator, Object value, Object reference, Map<String, Object> parameters) {
        var sample = new DataSample("sample", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(),
                Map.of("reference", reference));
        var prediction = new PredictionResult("sample", "fixed", Map.of("value", value), null, null, null, null, List.of());
        return evaluator.evaluate(sample, prediction, new EvaluationContext("project", "run", "suite", parameters))
                .getScore();
    }

    /** 旧默认值、显式上调及最大许可边界。 */
    @Test
    void rejectsUnboundedTokenOverrides() {
        String longText = "例".repeat(2049);
        assertThatThrownBy(() -> score(metrics.tokenF1(), longText, longText, Map.of()))
                .hasMessage("METRIC_INPUT_TOO_LONG");
        assertThat(score(metrics.tokenF1(), longText, longText, Map.of("maxTokens", 8192))).isEqualTo(1);
        for (var value : List.of(0, 8193, 1.5)) {
            assertThatThrownBy(() -> score(metrics.tokenF1(), "a", "b", Map.of("maxTokens", value)))
                    .hasMessage("METRIC_CONFIG_INVALID");
        }
        assertThatThrownBy(() -> score(metrics.regex(), "secret", "a", Map.of("pattern", "[")))
                .hasMessage("METRIC_CONFIG_INVALID");
    }
}
