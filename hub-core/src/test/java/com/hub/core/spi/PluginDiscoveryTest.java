package com.hub.core.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.EvalMode;
import com.hub.core.enums.Modality;
import com.hub.core.enums.PairwiseOutcome;
import com.hub.core.model.DataSample;
import com.hub.core.spi.eval.Evaluator;
import com.hub.core.spi.eval.PairwiseEvaluator;
import com.hub.core.spi.eval.PointwiseEvaluator;
import com.hub.core.spi.pipeline.BatchOperator;
import com.hub.core.spi.pipeline.DataOperator;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.core.spi.sut.SutAdapter;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/** 插件发现测试，验证无需 Spring 容器即可通过 ServiceLoader 发现并调用测试提供者。 */
class PluginDiscoveryTest {

    /** 验证无 Spring 容器和厂商 SDK 时仍可发现并调用被测对象测试桩。 */
    @Test
    void discoversAndInvokesSutWithoutASpringContextOrVendorSdk() {
        var sut = discover(SutAdapter.class).getFirst();
        var sample = sample();
        var config = new SutConfig("p", "model@1", null, null, Map.of());
        var result = sut.predict(sample, config);
        assertEquals("fixture-echo", sut.type());
        assertEquals(sample.getSampleId(), result.getSampleId());
        assertEquals(config.getSutVersion(), result.getSutVersion());
        assertEquals(sample.getPayload(), result.getOutput());
        assertTrue(sut.canonicalConfigHash(config).matches("[0-9a-f]{64}"));
        assertNull(result.getInputTokens());
    }

    /** 验证通过公共算子接口发现逐条和批量提供者，并保留空结果及不可变输出语义。 */
    @Test
    void discoversRowAndBatchThroughTheirCommonOperatorType() {
        var plugins = discover(DataOperator.class);
        assertEquals(2, plugins.size());
        var row =
                (RowOperator)
                        plugins.stream()
                                .filter(RowOperator.class::isInstance)
                                .findFirst()
                                .orElseThrow();
        var batch =
                (BatchOperator)
                        plugins.stream()
                                .filter(BatchOperator.class::isInstance)
                                .findFirst()
                                .orElseThrow();
        var context = new PipelineContext("p", "run", "v1", DataSplit.EVAL, Map.of());
        assertTrue(row.apply(sample(), context).isEmpty());
        var source = List.of(sample());
        assertEquals(source, batch.apply(source, context));
        assertThrows(
                UnsupportedOperationException.class, () -> batch.apply(source, context).clear());
        assertTrue(batch.apply(List.of(), context).isEmpty());
    }

    /** 验证可发现单点和成对评测提供者，且返回与模式匹配的结果。 */
    @Test
    void discoversBothEvaluationModesAndReturnsTypedResults() {
        var plugins = discover(Evaluator.class);
        assertEquals(2, plugins.size());
        var point =
                (PointwiseEvaluator)
                        plugins.stream()
                                .filter(PointwiseEvaluator.class::isInstance)
                                .findFirst()
                                .orElseThrow();
        var pair =
                (PairwiseEvaluator)
                        plugins.stream()
                                .filter(PairwiseEvaluator.class::isInstance)
                                .findFirst()
                                .orElseThrow();
        var sample = sample();
        var prediction =
                discover(SutAdapter.class)
                        .getFirst()
                        .predict(sample, new SutConfig("p", "model@1", null, null, Map.of()));
        var context = new EvaluationContext("p", "eval-1", "suite@1", Map.of());
        assertEquals(EvalMode.POINTWISE, point.evalMode());
        assertEquals(1.0, point.evaluate(sample, prediction, context).getScore());
        assertEquals(EvalMode.PAIRWISE, pair.evalMode());
        assertEquals(
                PairwiseOutcome.TIE,
                pair.evaluate(sample, prediction, prediction, context).getOutcome());
    }

    /**
     * 通过当前测试类加载器发现指定 SPI 的所有提供者。
     *
     * @param <T> 待发现插件的 SPI 接口类型。
     * @param type 需要动态发现的 SPI 接口类型。
     * @return 已实例化的测试插件列表。
     */
    private <T> List<T> discover(Class<T> type) {
        return ServiceLoader.load(type, getClass().getClassLoader()).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
    }

    /**
     * 创建包含固定指纹和文本提示的样本，供插件发现及调用测试使用。
     *
     * @return 当前场景使用的测试样本。
     */
    private DataSample sample() {
        return new DataSample(
                "s1",
                Modality.TEXT,
                DataSplit.EVAL,
                List.of(),
                List.of(),
                Map.of("prompt", "hello"),
                "b".repeat(64));
    }
}
