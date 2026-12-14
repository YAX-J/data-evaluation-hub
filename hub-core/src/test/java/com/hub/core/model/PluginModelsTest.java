package com.hub.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidTypeIdException;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.contract.gate.AbsoluteThresholdPolicy;
import com.hub.core.contract.gate.GatePolicy;
import com.hub.core.contract.gate.HardBlockerPolicy;
import com.hub.core.contract.gate.RelativeRegressionPolicy;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.ComparisonOperator;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.GateStatus;
import com.hub.core.enums.PairwiseOutcome;
import com.hub.core.enums.RegressionUnit;
import com.hub.core.exception.HubException;
import com.hub.core.vo.eval.MetricScore;
import com.hub.core.vo.eval.PairwiseResult;
import com.hub.core.vo.gate.GateExecutionResult;
import com.hub.core.vo.gate.GateRuleResult;
import com.hub.core.vo.pipeline.OperatorMetrics;
import com.hub.core.vo.sut.PredictionResult;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 插件共享数据对象测试，覆盖序列化、字段边界、深层复制及门禁类型白名单。 */
class PluginModelsTest {

    /** 供测试执行字段和方法约束校验的工厂，测试结束后关闭。 */
    private static ValidatorFactory factory;

    /** 用于验证 JSON 序列化与恢复行为的对象映射器。 */
    private final ObjectMapper mapper =
            new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    /** 创建测试用字段和方法校验工厂，使用无需表达式语言的消息插值器。 */
    @BeforeAll
    static void initializeValidation() {
        factory =
                Validation.byDefaultProvider()
                        .configure()
                        .messageInterpolator(new ParameterMessageInterpolator())
                        .buildValidatorFactory();
    }

    /** 关闭测试校验工厂并释放相关资源。 */
    @AfterAll
    static void closeValidation() {
        factory.close();
    }

    /**
     * 验证各类插件数据载体可以 JSON 往返恢复，并满足已声明的字段约束。
     *
     * @param model 待验证 JSON 往返和字段约束的数据对象。
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @ParameterizedTest
    @MethodSource("validModels")
    void allNewCarriersRoundTripAndSatisfyTheirFieldConstraints(Object model) throws Exception {
        String json = mapper.writeValueAsString(model);
        assertEquals(model, mapper.readValue(json, model.getClass()));
        assertTrue(factory.getValidator().validate(model).isEmpty());
    }

    /**
     * 提供各类合法插件共享对象，覆盖不同数据载体的序列化契约。
     *
     * @return 按类型组织的合法对象参数流。
     */
    static Stream<Arguments> validModels() {
        return Stream.of(
                        new SutConfig(
                                "p",
                                "sut@1",
                                URI.create("https://example.com/predict"),
                                "credential-ref",
                                Map.of()),
                        prediction(),
                        new PipelineContext("p", "run", "v1", DataSplit.GOLD, Map.of()),
                        new OperatorMetrics(1, 2, 0, 0, 5),
                        new EvaluationContext("p", "eval-1", "suite@1", Map.of()),
                        score(),
                        new PairwiseResult(
                                PairwiseOutcome.NEEDS_REVIEW,
                                score(),
                                score(),
                                "position conflict"),
                        new AbsoluteThresholdPolicy(
                                "accuracy-min", "accuracy", ComparisonOperator.GTE, 0.92),
                        new RelativeRegressionPolicy(
                                "latency-regression", "p95", RegressionUnit.RATIO, 0.05, false),
                        new HardBlockerPolicy("safety", "safe"),
                        rule(),
                        new GateExecutionResult("p", "eval-1", GateStatus.WARN, List.of(rule())))
                .map(Arguments::of);
    }

    /**
     * 验证门禁规则恢复正确的密封子类型，并拒绝未注册的类型判别值。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void gateRulesPreserveTheirSealedSubtypeAndRejectUnknownKinds() throws Exception {
        List<GatePolicy> rules =
                List.of(
                        new AbsoluteThresholdPolicy("a", "accuracy", ComparisonOperator.GTE, 0.9),
                        new RelativeRegressionPolicy(
                                "b", "accuracy", RegressionUnit.ABSOLUTE, 0.005, true),
                        new HardBlockerPolicy("c", "safe"));
        for (GatePolicy policy : rules) {
            String json = mapper.writerFor(GatePolicy.class).writeValueAsString(policy);
            assertTrue(mapper.readTree(json).hasNonNull("kind"));
            assertEquals(policy, mapper.readValue(json, GatePolicy.class));
        }
        assertThrows(
                InvalidTypeIdException.class,
                () ->
                        mapper.readValue(
                                "{\"kind\":\"CUSTOM_CODE\",\"ruleId\":\"x\",\"metric\":\"safe\"}",
                                GatePolicy.class));
    }

    /** 验证配置、上下文、预测和门禁结果不保留调用方可变集合引用。 */
    @Test
    void configurationAndResultsDefensivelyCopyAllNestedCollections() {
        var nested = new HashMap<String, Object>();
        nested.put("value", "original");
        var parameters = new HashMap<String, Object>(Map.of("nested", nested));
        var trace = new ArrayList<Map<String, Object>>(List.of(nested));
        var config = new SutConfig("p", "sut@1", null, null, parameters);
        var pipeline = new PipelineContext("p", "run", "v1", DataSplit.EVAL, parameters);
        var eval = new EvaluationContext("p", "eval", "suite@1", parameters);
        var prediction =
                new PredictionResult("s", "sut@1", parameters, null, null, null, null, trace);
        nested.put("value", "changed");
        parameters.clear();
        trace.clear();
        for (Map<String, Object> frozen :
                List.of(
                        config.getParameters(),
                        pipeline.getParameters(),
                        eval.getParameters(),
                        prediction.getOutput())) {
            assertEquals("original", ((Map<?, ?>) frozen.get("nested")).get("value"));
            assertThrows(UnsupportedOperationException.class, frozen::clear);
            assertThrows(
                    UnsupportedOperationException.class,
                    () -> ((Map<?, ?>) frozen.get("nested")).clear());
        }
        assertEquals("original", prediction.getTrace().getFirst().get("value"));
        assertThrows(UnsupportedOperationException.class, () -> prediction.getTrace().clear());
        assertThrows(
                UnsupportedOperationException.class,
                () -> prediction.getTrace().getFirst().clear());
        var ruleList = new ArrayList<>(List.of(rule()));
        var result = new GateExecutionResult("p", "eval", GateStatus.WARN, ruleList);
        ruleList.clear();
        assertEquals(1, result.getRuleResults().size());
        assertThrows(UnsupportedOperationException.class, () -> result.getRuleResults().clear());
    }

    /**
     * 验证未知耗时及 Token 用量保持为空，已观测的零值不会丢失。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void unknownUsageIsNullWhileObservedZeroRemainsZero() throws Exception {
        var unknown = mapper.readTree(mapper.writeValueAsString(prediction()));
        assertFalse(unknown.has("usageComplete"));
        for (String name : List.of("latencyMs", "ttftMs", "inputTokens", "outputTokens")) {
            assertTrue(unknown.has(name));
            assertTrue(unknown.get(name).isNull());
        }
        var zero = new PredictionResult("s", "sut@1", Map.of(), 0L, 0L, 0L, 0L, List.of());
        assertEquals(0L, zero.getInputTokens());
        assertEquals(
                zero, mapper.readValue(mapper.writeValueAsString(zero), PredictionResult.class));
    }

    /**
     * 保留部分用量标记，禁止将缺失计数声明为完整。
     *
     * @throws Exception 预测 JSON 往返失败。
     */
    @Test
    void preservesPartialUsageAndRequiresBothCompleteCounts() throws Exception {
        var builder = PredictionResult.builder().sampleId("s").sutVersion("v1").output(Map.of())
                .inputTokens(0L).trace(List.of()).usageComplete(false);
        var partial = builder.build();
        assertEquals(partial, mapper.readValue(mapper.writeValueAsBytes(partial), PredictionResult.class));
        assertThrows(IllegalArgumentException.class, () -> builder.usageComplete(true).build());
        assertTrue(builder.outputTokens(0L).build().getUsageComplete());
    }

    /** 验证默认字符串表示排除地址、凭证引用和插件参数，避免日志泄露。 */
    @Test
    void configurationToStringExcludesCredentialReferenceEndpointAndParameters() {
        var config =
                new SutConfig(
                        "p",
                        "sut@1",
                        URI.create("https://example.com/?token=secret-token"),
                        "private-credential-ref",
                        Map.of("key", "private-parameter"));
        String log = config.toString();
        assertFalse(log.contains("secret-token"));
        assertFalse(log.contains("private-credential-ref"));
        assertFalse(log.contains("private-parameter"));
    }

    /**
     * 验证归一化分值允许闭区间 [0, 1] 的边界及中间值。
     *
     * @param value 本次参数化测试使用的边界值或非法值。
     */
    @ParameterizedTest
    @ValueSource(doubles = {0.0, 0.5, 1.0})
    void normalizedScoreAcceptsBothBoundaries(double value) {
        assertEquals(
                value,
                new MetricScore("accuracy", value, null, value == 1.0, "boundary").getScore());
    }

    /**
     * 验证越界、NaN 和无穷大的归一化分值被拒绝。
     *
     * @param value 本次参数化测试使用的边界值或非法值。
     */
    @ParameterizedTest
    @ValueSource(
            doubles = {
                -0.001,
                1.001,
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY
            })
    void normalizedScoreRejectsOutOfRangeAndNonFiniteValues(double value) {
        assertThrows(
                HubException.class,
                () -> new MetricScore("accuracy", value, null, false, "invalid"));
    }

    /** 验证原始单位阈值及回归容忍度只保存声明，不在构造时执行门禁判断。 */
    @Test
    void rawThresholdsUseMetricUnitsAndDoNotRunGateJudgment() {
        assertEquals(
                1500.0,
                new AbsoluteThresholdPolicy("p95", "p95_ms", ComparisonOperator.LTE, 1500.0)
                        .getThreshold());
        assertEquals(
                -2.0,
                new AbsoluteThresholdPolicy("reward", "reward", ComparisonOperator.GTE, -2.0)
                        .getThreshold());
        assertEquals(
                0.05,
                new RelativeRegressionPolicy("r", "p95", RegressionUnit.RATIO, 0.05, false)
                        .getTolerance());
        assertEquals(
                GateStatus.WARN,
                new GateExecutionResult("p", "eval", GateStatus.WARN, List.of(rule())).getStatus());
    }

    /**
     * 验证缺失字段、非法数值和无效集合在对象构造时被拒绝。
     *
     * @param construct 预期违反字段约束的对象构造操作。
     */
    @ParameterizedTest
    @MethodSource("invalidCarriers")
    void rejectsMissingMalformedOrNegativeFields(Supplier<?> construct) {
        assertThrows(HubException.class, construct::get);
    }

    /**
     * 提供缺失字段、非法数值和无效集合的构造场景。
     *
     * @return 应被字段约束拒绝的对象构造器参数流。
     */
    static Stream<Arguments> invalidCarriers() {
        List<Supplier<?>> constructors =
                List.of(
                        () -> new SutConfig(null, "sut", null, null, Map.of()),
                        () -> new SutConfig("p", " ", null, null, Map.of()),
                        () -> new SutConfig("p", "sut", null, " ", Map.of()),
                        () -> new SutConfig("p", "sut", null, null, null),
                        () ->
                                new PredictionResult(
                                        " ", "sut", Map.of(), null, null, null, null, List.of()),
                        () ->
                                new PredictionResult(
                                        "s", " ", Map.of(), null, null, null, null, List.of()),
                        () ->
                                new PredictionResult(
                                        "s", "sut", null, null, null, null, null, List.of()),
                        () ->
                                new PredictionResult(
                                        "s", "sut", Map.of(), -1L, null, null, null, List.of()),
                        () ->
                                new PredictionResult(
                                        "s", "sut", Map.of(), null, -1L, null, null, List.of()),
                        () ->
                                new PredictionResult(
                                        "s", "sut", Map.of(), null, null, -1L, null, List.of()),
                        () ->
                                new PredictionResult(
                                        "s", "sut", Map.of(), null, null, null, -1L, List.of()),
                        () ->
                                new PredictionResult(
                                        "s", "sut", Map.of(), null, null, null, null, null),
                        () ->
                                new PredictionResult(
                                        "s",
                                        "sut",
                                        Map.of(),
                                        null,
                                        null,
                                        null,
                                        null,
                                        Arrays.asList((Map<String, Object>) null)),
                        () -> new PipelineContext("p", "run", "v1", null, Map.of()),
                        () -> new PipelineContext("p", "run", " ", DataSplit.EVAL, Map.of()),
                        () -> new PipelineContext("p", "run", "v1", DataSplit.EVAL, null),
                        () -> new EvaluationContext("p", null, "suite", Map.of()),
                        () -> new EvaluationContext("p", "eval", " ", Map.of()),
                        () -> new EvaluationContext("p", "eval", "suite", null),
                        () -> new MetricScore(" ", 0.5, null, false, "invalid"),
                        () -> new MetricScore("m", null, null, false, "invalid"),
                        () -> new MetricScore("m", 0.5, Double.NaN, false, "invalid"),
                        () -> new MetricScore("m", 0.5, null, false, " "),
                        () -> new PairwiseResult(null, score(), score(), "invalid"),
                        () -> new PairwiseResult(PairwiseOutcome.TIE, null, score(), "invalid"),
                        () -> new PairwiseResult(PairwiseOutcome.TIE, score(), null, "invalid"),
                        () -> new AbsoluteThresholdPolicy("r", "m", null, 1.0),
                        () -> new AbsoluteThresholdPolicy("r", "m", ComparisonOperator.GTE, null),
                        () ->
                                new AbsoluteThresholdPolicy(
                                        "r", "m", ComparisonOperator.GTE, Double.POSITIVE_INFINITY),
                        () -> new RelativeRegressionPolicy("r", "m", null, 0.1, true),
                        () ->
                                new RelativeRegressionPolicy(
                                        "r", "m", RegressionUnit.RATIO, -0.1, true),
                        () ->
                                new RelativeRegressionPolicy(
                                        "r", "m", RegressionUnit.RATIO, Double.NaN, true),
                        () ->
                                new RelativeRegressionPolicy(
                                        "r", "m", RegressionUnit.ABSOLUTE, 0.1, null),
                        () -> new HardBlockerPolicy(" ", "safe"),
                        () -> new HardBlockerPolicy("r", null),
                        () -> new GateRuleResult("r", "m", null, "invalid", null, null),
                        () -> new GateRuleResult("r", "m", GateStatus.FAIL, " ", null, null),
                        () ->
                                new GateRuleResult(
                                        "r", "m", GateStatus.FAIL, "invalid", Double.NaN, null),
                        () ->
                                new GateRuleResult(
                                        "r",
                                        "m",
                                        GateStatus.FAIL,
                                        "invalid",
                                        null,
                                        Double.NEGATIVE_INFINITY),
                        () ->
                                new GateExecutionResult(
                                        " ", "eval", GateStatus.FAIL, List.of(rule())),
                        () -> new GateExecutionResult("p", "eval", null, List.of(rule())),
                        () -> new GateExecutionResult("p", "eval", GateStatus.FAIL, null),
                        () -> new GateExecutionResult("p", "eval", GateStatus.FAIL, List.of()),
                        () ->
                                new GateExecutionResult(
                                        "p",
                                        "eval",
                                        GateStatus.FAIL,
                                        Arrays.asList((GateRuleResult) null)),
                        () -> new OperatorMetrics(-1, 0, 0, 0, 0),
                        () -> new OperatorMetrics(0, -1, 0, 0, 0),
                        () -> new OperatorMetrics(0, 0, -1, 0, 0),
                        () -> new OperatorMetrics(0, 0, 0, -1, 0),
                        () -> new OperatorMetrics(0, 0, 0, 0, -1));
        return constructors.stream().map(Arguments::of);
    }

    /**
     * 创建观测数据未知的预测结果测试对象。
     *
     * @return 包含固定输出和空观测值的预测结果。
     */
    private static PredictionResult prediction() {
        return new PredictionResult(
                "s", "sut@1", Map.of("answer", "hello"), null, null, null, null, List.of());
    }

    /**
     * 创建合法的指标得分测试对象。
     *
     * @return 包含分值和解释的指标得分。
     */
    private static MetricScore score() {
        return new MetricScore("accuracy", 0.5, null, true, "fixture");
    }

    /**
     * 创建基线不可用且状态为告警的门禁规则结果测试对象。
     *
     * @return 用于结果载体测试的规则明细。
     */
    private static GateRuleResult rule() {
        return new GateRuleResult(
                "r", "accuracy", GateStatus.WARN, "baseline unavailable", 0.9, null);
    }
}
