package com.hub.core.spi;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.model.DataSample;
import com.hub.core.spi.eval.Evaluator;
import com.hub.core.spi.eval.PairwiseEvaluator;
import com.hub.core.spi.eval.PointwiseEvaluator;
import com.hub.core.spi.fixture.SpiFixtures;
import com.hub.core.spi.pipeline.BatchOperator;
import com.hub.core.spi.pipeline.DataOperator;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.core.spi.sut.SutAdapter;
import com.hub.core.vo.sut.PredictionResult;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 插件方法约束测试，验证调用参数、返回值、元数据及列表元素上的校验声明。 */
class PluginMethodValidationTest {

    /** 供测试执行字段和方法约束校验的工厂，测试结束后关闭。 */
    private static ValidatorFactory factory;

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
     * 验证插件方法的每个必填参数及返回值都能被显式方法校验发现空引用。
     *
     * @param plugin 用于验证接口约束的测试插件。
     * @param method 需要校验参数和返回值的插件方法。
     * @param parameters 与目标方法逐个对应的合法实参数组。
     */
    @ParameterizedTest
    @MethodSource("invocations")
    void validatesEveryInvocationParameterAndRequiredResult(
            Object plugin,
            Method method,
            Object[] parameters) {
        var executable = factory.getValidator().forExecutables();
        assertTrue(executable.validateParameters(plugin, method, parameters).isEmpty());
        for (int index = 0; index < parameters.length; index++) {
            Object[] invalid = parameters.clone();
            invalid[index] = null;
            assertFalse(
                    executable.validateParameters(plugin, method, invalid).isEmpty(),
                    method + " parameter " + index);
        }
        assertFalse(
                executable.validateReturnValue(plugin, method, null).isEmpty(), method.toString());
    }

    /**
     * 提供每个插件调用方法及其合法实参，用于逐参数和返回值校验。
     *
     * @return 包含测试提供者、方法及参数数组的参数流。
     * @throws Exception 反射解析目标接口方法失败时抛出。
     */
    static Stream<Arguments> invocations() throws Exception {
        var sample = sample();
        var sut = new SpiFixtures.EchoSut();
        var config = new SutConfig("p", "sut@1", null, null, Map.of());
        var prediction = sut.predict(sample, config);
        var pipeline = new PipelineContext("p", "run", "v1", DataSplit.EVAL, Map.of());
        var eval = new EvaluationContext("p", "eval", "suite@1", Map.of());

        return Stream.of(
                Arguments.of(
                        sut,
                        SutAdapter.class.getMethod("predict", DataSample.class, SutConfig.class),
                        new Object[] {sample, config}),
                Arguments.of(
                        sut,
                        SutAdapter.class.getMethod("canonicalConfigHash", SutConfig.class),
                        new Object[] {config}),
                Arguments.of(
                        new SpiFixtures.FilterRow(),
                        RowOperator.class.getMethod(
                                "apply", DataSample.class, PipelineContext.class),
                        new Object[] {sample, pipeline}),
                Arguments.of(
                        new SpiFixtures.IdentityBatch(),
                        BatchOperator.class.getMethod("apply", List.class, PipelineContext.class),
                        new Object[] {List.of(sample), pipeline}),
                Arguments.of(
                        new SpiFixtures.Pointwise(),
                        PointwiseEvaluator.class.getMethod(
                                "evaluate",
                                DataSample.class,
                                PredictionResult.class,
                                EvaluationContext.class),
                        new Object[] {sample, prediction, eval}),
                Arguments.of(
                        new SpiFixtures.Pairwise(),
                        PairwiseEvaluator.class.getMethod(
                                "evaluate",
                                DataSample.class,
                                PredictionResult.class,
                                PredictionResult.class,
                                EvaluationContext.class),
                        new Object[] {sample, prediction, prediction, eval}));
    }

    /**
     * 验证算子列表中的空元素被拒绝，同时允许表示过滤的空结果列表。
     *
     * @throws Exception 反射解析目标接口方法失败时抛出。
     */
    @Test
    void rejectsNullElementsWhilePermittingEmptyOperatorResults() throws Exception {
        var executable = factory.getValidator().forExecutables();
        var row = new SpiFixtures.FilterRow();
        var rowMethod =
                RowOperator.class.getMethod("apply", DataSample.class, PipelineContext.class);
        assertTrue(executable.validateReturnValue(row, rowMethod, List.of()).isEmpty());
        assertFalse(
                executable
                        .validateReturnValue(row, rowMethod, Arrays.asList((DataSample) null))
                        .isEmpty());
        var batch = new SpiFixtures.IdentityBatch();
        var method = BatchOperator.class.getMethod("apply", List.class, PipelineContext.class);
        var context = new PipelineContext("p", "run", "v1", DataSplit.EVAL, Map.of());
        assertFalse(
                executable
                        .validateParameters(
                                batch,
                                method,
                                new Object[] {Arrays.asList((DataSample) null), context})
                        .isEmpty());
    }

    /**
     * 验证插件标识、版本、评测模式和配置哈希的元数据约束。
     *
     * @throws Exception 反射解析目标接口方法失败时抛出。
     */
    @Test
    void validatesPluginIdentityModeAndHashMetadata() throws Exception {
        var executable = factory.getValidator().forExecutables();
        var sut = new SpiFixtures.EchoSut();
        assertFalse(
                executable
                        .validateReturnValue(sut, SutAdapter.class.getMethod("type"), " ")
                        .isEmpty());
        assertFalse(
                executable
                        .validateReturnValue(
                                sut,
                                SutAdapter.class.getMethod("canonicalConfigHash", SutConfig.class),
                                "bad")
                        .isEmpty());
        var row = new SpiFixtures.FilterRow();
        assertFalse(
                executable
                        .validateReturnValue(row, DataOperator.class.getMethod("id"), "")
                        .isEmpty());
        assertFalse(
                executable
                        .validateReturnValue(row, DataOperator.class.getMethod("version"), "")
                        .isEmpty());
        var point = new SpiFixtures.Pointwise();
        assertFalse(
                executable
                        .validateReturnValue(point, Evaluator.class.getMethod("id"), "")
                        .isEmpty());
        assertFalse(
                executable
                        .validateReturnValue(point, Evaluator.class.getMethod("version"), "")
                        .isEmpty());
        assertFalse(
                executable
                        .validateReturnValue(point, Evaluator.class.getMethod("evalMode"), null)
                        .isEmpty());
    }

    /**
     * 创建字段约束合法的样本，供 SPI 方法参数与返回值校验使用。
     *
     * @return 当前场景使用的测试样本。
     */
    private static DataSample sample() {
        return new DataSample(
                "s", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of(), "b".repeat(64));
    }
}
