package com.hub.controlplane.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.hub.clients.eval.EvaluationClient;
import com.hub.clients.pipeline.PipelineClient;
import com.hub.controlplane.config.GovernanceProperties;
import com.hub.controlplane.service.auth.InternalCaller;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.controlplane.service.registry.PluginCatalogService;
import com.hub.controlplane.service.registry.PluginSchemaValidator;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.exception.HubException;
import feign.FeignException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证控制面在服务滚动切换期间查询真实插件目录的降级与重试语义。 */
class PluginCatalogRotationTest {

    /** 测试候选旧值。 */
    private static final String OLD = "older-".repeat(8);

    /** 测试候选新值。 */
    private static final String NEXT = "newer-".repeat(8);

    /** 测试评测服务值。 */
    private static final String EVAL = "eval-".repeat(8);

    /** 加工目录客户端。 */
    private final PipelineClient pipeline = mock(PipelineClient.class);

    /** 评测目录客户端。 */
    private final EvaluationClient evaluation = mock(EvaluationClient.class);

    /** 控制面先更换首选密钥时，远端旧副本仍能用第二候选提供完整目录。 */
    @Test
    void retriesOnlyForbiddenAndMergesCatalogs() {
        doThrow(failure(403)).when(pipeline).plugins(NEXT);
        when(pipeline.plugins(OLD)).thenReturn(List.of(
                new PluginDescriptor("op", "1", "算子", "", PluginKind.OPERATOR, PluginCapability.ROW, Map.of())));
        when(evaluation.plugins(EVAL)).thenReturn(List.of(
                new PluginDescriptor("metric", "1", "指标", "", PluginKind.EVALUATOR, PluginCapability.POINTWISE, Map.of())));

        assertEquals(2, service().list().size());
        verify(pipeline).plugins(OLD);
    }

    /** 服务不可用直接结束，全部候选被拒也只暴露统一错误信息。 */
    @Test
    void failsClosedForTransportErrorsAndRejectedCandidates() {
        doThrow(failure(503)).when(pipeline).plugins(NEXT);
        var unavailable = assertThrows(HubException.class, () -> service().list());
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, unavailable.getErrorCode());
        verify(pipeline, never()).plugins(OLD);

        doThrow(failure(403)).when(pipeline).plugins(NEXT);
        doThrow(failure(403)).when(pipeline).plugins(OLD);
        var rejected = assertThrows(HubException.class, () -> service().list());
        assertEquals(ErrorCode.SERVICE_UNAVAILABLE, rejected.getErrorCode());
        assertFalse(rejected.getMessage().contains(NEXT));
        assertFalse(rejected.getMessage().contains(OLD));
    }

    /**
     * 构造具备两个有效轮换候选的目录服务。
     *
     * @return 被测服务。
     */
    private PluginCatalogService service() {
        var properties = new GovernanceProperties();
        properties.setServiceTokens(Map.of(InternalCaller.PIPELINE.getServiceId(), List.of(NEXT, OLD),
                InternalCaller.EVAL_ENGINE.getServiceId(), List.of(EVAL)));
        return new PluginCatalogService(pipeline, evaluation, new InternalServiceGuard(properties),
                mock(PluginSchemaValidator.class));
    }

    /**
     * 模拟指定下游 HTTP 状态及只允许在内部消化的异常说明。
     *
     * @param status 下游状态。
     * @return 客户端异常。
     */
    private FeignException failure(int status) {
        var failure = mock(FeignException.class);
        when(failure.status()).thenReturn(status);
        when(failure.getMessage()).thenReturn(NEXT);
        return failure;
    }
}
