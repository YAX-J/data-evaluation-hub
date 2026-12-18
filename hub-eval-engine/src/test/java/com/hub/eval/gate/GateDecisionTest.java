package com.hub.eval.gate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.vo.gate.GateRuleResult;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.hub.core.bo.gate.GateEvidence;
import com.hub.core.contract.gate.AbsoluteThresholdPolicy;
import com.hub.core.contract.gate.GatePolicy;
import com.hub.core.contract.gate.HardBlockerPolicy;
import com.hub.core.contract.gate.RelativeRegressionPolicy;
import com.hub.core.enums.BaselineMissingBehavior;
import com.hub.core.enums.ComparisonOperator;
import com.hub.core.enums.GateStatus;
import com.hub.core.enums.RegressionUnit;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/** 验证门禁纯判定的数值边界、指标方向和红线优先级。 */
class GateDecisionTest {

    /** 固定纯判定入口。 */
    private final GateDecision decision = new GateDecision();

    /**
     * 验证绝对阈值运算符，包括等于边界及缺失评分。
     *
     * @param operator 阈值方向。
     * @param value 当前观测。
     * @param outcome 预期状态。
     */
    @ParameterizedTest
    @CsvSource({"GTE,0.8,PASS", "GTE,0.79,FAIL", "LTE,0.8,PASS", "LTE,0.81,FAIL",
            "EQ,0.8,PASS", "EQ,0.800001,FAIL", "GTE,,FAIL"})
    void absoluteThreshold(ComparisonOperator operator, String value, GateStatus outcome) {
        var rule = new AbsoluteThresholdPolicy("rule", "metric", operator, 0.8);
        var actual = decision.evaluate("project", "task", List.of(rule),
                Map.of("rule", evidence(value, 0)), null, BaselineMissingBehavior.BLOCK);
        assertEquals(outcome, actual.getStatus());
        if (value == null) {
            assertEquals("CURRENT_METRIC_MISSING", actual.getRuleResults().getFirst().getReason());
        }
    }

    /**
     * 验证比例退化、原始单位、两个方向和基线缺失分支。
     *
     * @param unit 比较单位。
     * @param higher 是否高优。
     * @param value 当前值。
     * @param base 基线值。
     * @param baselineMissing 基线任务是否完全缺失。
     * @param behavior 缺失处理。
     * @param outcome 预期总状态。
     * @param reason 预期原因。
     */
    @ParameterizedTest
    @MethodSource("regressions")
    void regression(
            RegressionUnit unit, boolean higher, String value, String base, boolean baselineMissing,
            BaselineMissingBehavior behavior, GateStatus outcome, String reason) {
        var rule = new RelativeRegressionPolicy("rule", "metric", unit, 0.1, higher);
        var result = decision.evaluate("project", "task", List.of(rule), Map.of("rule", evidence(value, 0)),
                baselineMissing ? null : Map.of("rule", evidence(base, 0)), behavior);
        assertEquals(outcome, result.getStatus());
        assertEquals(reason, result.getRuleResults().getFirst().getReason());
    }

    /**
     * 提供关键回归分支与等值边界。
     *
     * @return 参数案例。
     */
    private static Stream<Arguments> regressions() {
        var absolute = RegressionUnit.ABSOLUTE;
        var ratio = RegressionUnit.RATIO;
        var block = BaselineMissingBehavior.BLOCK;
        var warn = BaselineMissingBehavior.ABSOLUTE_ONLY_WITH_WARNING;
        return Stream.of(
                Arguments.of(absolute, true, "0.9", "1", false, block, GateStatus.PASS, "REGRESSION_PASSED"),
                Arguments.of(absolute, true, "0.89", "1", false, block, GateStatus.FAIL, "REGRESSION_LIMIT_EXCEEDED"),
                Arguments.of(absolute, false, "0.11", "0", false, block, GateStatus.FAIL, "REGRESSION_LIMIT_EXCEEDED"),
                Arguments.of(absolute, false, "0.1", "0", false, block, GateStatus.PASS, "REGRESSION_PASSED"),
                Arguments.of(ratio, false, "11", "10", false, block, GateStatus.PASS, "REGRESSION_PASSED"),
                Arguments.of(ratio, false, "11.01", "10", false, block, GateStatus.FAIL, "REGRESSION_LIMIT_EXCEEDED"),
                Arguments.of(ratio, true, "-11", "-10", false, block, GateStatus.PASS, "REGRESSION_PASSED"),
                Arguments.of(ratio, true, "1", "0", false, block, GateStatus.FAIL, "BASELINE_ZERO"),
                Arguments.of(ratio, true, "1", "0", false, warn, GateStatus.WARN, "BASELINE_ZERO"),
                Arguments.of(ratio, true, "1", null, true, warn, GateStatus.WARN, "BASELINE_NOT_FOUND"),
                Arguments.of(ratio, true, "1", null, true, block, GateStatus.FAIL, "BASELINE_NOT_FOUND"),
                Arguments.of(ratio, true, "1", null, false, warn, GateStatus.WARN, "BASELINE_METRIC_MISSING"),
                Arguments.of(ratio, true, "1", null, false, block, GateStatus.FAIL, "BASELINE_METRIC_MISSING"),
                Arguments.of(ratio, true, null, "1", false, warn, GateStatus.WARN, "CURRENT_METRIC_MISSING"),
                Arguments.of(ratio, true, null, "1", false, block, GateStatus.FAIL, "CURRENT_METRIC_MISSING"));
    }

    /**
     * 均分及阈值达标时逐样本红线仍一票否决。
     *
     * @param violations 违规样本数。
     * @param expected 预期总状态。
     */
    @ParameterizedTest
    @CsvSource({"0,PASS", "1,FAIL", "10,FAIL"})
    void sampleBlockerOverridesAverage(long violations, GateStatus expected) {
        List<GatePolicy> rules = List.of(new AbsoluteThresholdPolicy("average", "safe", ComparisonOperator.GTE, 0.9),
                new HardBlockerPolicy("sample", "safe"));
        var observations = Map.of("average", evidence("0.99", 0), "sample", evidence("0.99", violations));
        var result = decision.evaluate("project", "task", rules, observations, null, BaselineMissingBehavior.BLOCK);
        assertEquals(expected, result.getStatus());
    }

    /** 红线无法确认时阻断，即使缺失基线策略只警告。 */
    @Test
    void blocksIncompleteSampleEvidence() {
        var result = decision.evaluate("project", "task", List.of(new HardBlockerPolicy("sample", "safe")),
                Map.of(), null, BaselineMissingBehavior.ABSOLUTE_ONLY_WITH_WARNING);
        assertEquals(GateStatus.FAIL, result.getStatus());
    }

    /**
     * 创建可包含缺失值的观测。
     *
     * @param value 指标数值。
     * @param violations 红线违规数。
     * @return 固定测试观测。
     */
    private GateEvidence evidence(String value, long violations) {
        return new GateEvidence(value == null ? null : new BigDecimal(value), violations, List.of());
    }

    /**
     * 显著性边界恰好等于 0.05 时保留告警与概率。
     *
     * @param probability 配对概率。
     * @param status 期望判定。
     */
    @ParameterizedTest
    @CsvSource({"0.049,FAIL", "0.05,WARN", "1,WARN"})
    void toleratesNoiseOnlyForRegression(double probability, GateStatus status) {
        var rule = new RelativeRegressionPolicy("rule", "metric", RegressionUnit.ABSOLUTE, 0.01, true);
        var result = decision.evaluate("project", "task", List.of(rule), Map.of("rule", evidence("0.5", 0)),
                Map.of("rule", evidence("0.8", 0)), BaselineMissingBehavior.BLOCK, Map.of("rule", probability));
        assertEquals(status, result.getStatus());
        assertEquals(probability, result.getRuleResults().getFirst().getPValue());
    }

    /** 审计快照使用统一的 pValue 字段，旧结果缺少字段时仍可读取。 */
    @org.junit.jupiter.api.Test
    void roundTripsProbability() throws Exception {
        var json = new ObjectMapper();
        var value = new GateRuleResult("id", "score", GateStatus.WARN, "noise", 0.3, 0.4, 0.5);
        var encoded = json.valueToTree(value);
        assertEquals(0.5, encoded.path("pValue").asDouble());
        assertEquals(value, json.treeToValue(encoded, GateRuleResult.class));
        var old = new GateRuleResult("id", "score", GateStatus.PASS, "ok", 0.3, 0.4);
        assertEquals(old, json.readValue(json.writeValueAsBytes(old), GateRuleResult.class));
    }
}
