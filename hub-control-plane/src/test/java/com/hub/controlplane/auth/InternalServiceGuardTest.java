package com.hub.controlplane.auth;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.hub.controlplane.config.GovernanceProperties;
import com.hub.controlplane.service.auth.InternalCaller;
import com.hub.controlplane.service.auth.InternalScope;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证按调用方拆分密钥、轮换窗口失败关闭及范围最小权限。 */
class InternalServiceGuardTest {

    /** 流水线测试密钥，长度满足部署下限。 */
    private static final String PIPELINE_TOKEN = "pipeline-test-secret-at-least-32-characters";

    /** 评测测试密钥，长度满足部署下限。 */
    private static final String EVAL_TOKEN = "eval-engine-secret-at-least-32-characters";

    /** 构造同时配置两个调用方的测试配置。 */
    private GovernanceProperties properties() {
        var properties = new GovernanceProperties();
        properties.setServiceTokens(
                Map.of(
                        InternalCaller.PIPELINE.getServiceId(), List.of(PIPELINE_TOKEN),
                        InternalCaller.EVAL_ENGINE.getServiceId(), List.of(EVAL_TOKEN)));

        return properties;
    }

    /** 两个调用方的轮换窗口发生交集时，授权和凭证装载均失败关闭。 */
    @Test
    void rejectsOverlappingRotationCandidates() {
        var properties = properties();
        properties.setServiceTokens(Map.of(
                InternalCaller.PIPELINE.getServiceId(), List.of(PIPELINE_TOKEN),
                InternalCaller.EVAL_ENGINE.getServiceId(), List.of(EVAL_TOKEN, PIPELINE_TOKEN)));
        var guard = new InternalServiceGuard(properties);

        for (var caller : List.of(InternalCaller.PIPELINE, InternalCaller.EVAL_ENGINE)) {
            var error = assertThrows(HubException.class, () -> guard.require(caller.getServiceId(), PIPELINE_TOKEN));
            assertEquals(ErrorCode.SERVICE_UNAVAILABLE, error.getErrorCode());
            assertFalse(error.getMessage().contains(PIPELINE_TOKEN));
            assertThrows(HubException.class, () -> guard.candidates(caller));
        }
    }

    /** 未知调用方不能凭任意密钥进入内部接口。 */
    @Test
    void rejectsUnknownCaller() {
        var guard = new InternalServiceGuard(properties());

        var exception =
                assertThrows(
                        HubException.class,
                        () -> guard.require("hub-unknown", PIPELINE_TOKEN));

        assertEquals(ErrorCode.FORBIDDEN, exception.getErrorCode());
        assertFalse(exception.getMessage().contains(PIPELINE_TOKEN));
    }

    /** 缺失或错误凭证返回 403，且不回显配置值。 */
    @Test
    void rejectsMissingOrWrongToken() {
        var guard = new InternalServiceGuard(properties());

        assertEquals(
                ErrorCode.FORBIDDEN,
                assertThrows(
                                HubException.class,
                                () -> guard.require(InternalCaller.PIPELINE.getServiceId(), null))
                        .getErrorCode());
        assertEquals(
                ErrorCode.FORBIDDEN,
                assertThrows(
                                HubException.class,
                                () -> guard.require(InternalCaller.PIPELINE.getServiceId(), ""))
                        .getErrorCode());
        var exception =
                assertThrows(
                        HubException.class,
                        () -> guard.require(InternalCaller.PIPELINE.getServiceId(), EVAL_TOKEN));

        assertEquals(ErrorCode.FORBIDDEN, exception.getErrorCode());
        assertFalse(exception.getMessage().contains(PIPELINE_TOKEN));
    }

    /** 正确调用方与密钥通过，并返回解析后的调用方。 */
    @Test
    void acceptsConfiguredCaller() {
        var guard = new InternalServiceGuard(properties());

        assertEquals(
                InternalCaller.PIPELINE,
                guard.require(InternalCaller.PIPELINE.getServiceId(), PIPELINE_TOKEN));
        assertEquals(
                InternalCaller.EVAL_ENGINE,
                guard.require(InternalCaller.EVAL_ENGINE.getServiceId(), EVAL_TOKEN));
    }

    /** 双密钥轮换窗口内旧、新密钥都可用，窗口外密钥被拒绝。 */
    @Test
    void acceptsBothKeysDuringRotationWindow() {
        String retired = "pipeline-retired-secret-at-least-32-characters";
        var properties = properties();
        properties.setServiceTokens(
                Map.of(InternalCaller.PIPELINE.getServiceId(), List.of(PIPELINE_TOKEN, retired)));
        var guard = new InternalServiceGuard(properties);

        assertDoesNotThrow(
                () -> guard.require(InternalCaller.PIPELINE.getServiceId(), PIPELINE_TOKEN));
        assertDoesNotThrow(
                () -> guard.require(InternalCaller.PIPELINE.getServiceId(), retired));
        assertEquals(
                ErrorCode.FORBIDDEN,
                assertThrows(
                                HubException.class,
                                () ->
                                        guard.require(
                                                InternalCaller.PIPELINE.getServiceId(),
                                                "pipeline-rotated-out-secret-32-characters"))
                        .getErrorCode());
    }

    /** 未配置密钥或配置全部过短时失败关闭为 503，不降级到共享口令。 */
    @Test
    void unconfiguredOrShortTokensFailClosed() {
        var guard = new InternalServiceGuard(new GovernanceProperties());
        assertEquals(
                ErrorCode.SERVICE_UNAVAILABLE,
                assertThrows(
                                HubException.class,
                                () -> guard.require(InternalCaller.PIPELINE.getServiceId(), "forged"))
                        .getErrorCode());

        var shortProperties = new GovernanceProperties();
        shortProperties.setServiceTokens(
                Map.of(InternalCaller.PIPELINE.getServiceId(), List.of("short", "also-short")));
        var shortGuard = new InternalServiceGuard(shortProperties);
        assertEquals(
                ErrorCode.SERVICE_UNAVAILABLE,
                assertThrows(
                                HubException.class,
                                () -> shortGuard.require(InternalCaller.PIPELINE.getServiceId(), "short"))
                        .getErrorCode());
    }

    /** 旧共享 internal-token 不再被接受，只有按调用方配置的密钥有效。 */
    @Test
    void legacySharedTokenIsNotAccepted() {
        String legacy = "legacy-shared-secret-at-least-32-characters";
        var properties = new GovernanceProperties();
        properties.setInternalToken(legacy);
        var guard = new InternalServiceGuard(properties);

        assertEquals(
                ErrorCode.SERVICE_UNAVAILABLE,
                assertThrows(
                                HubException.class,
                                () -> guard.require(InternalCaller.PIPELINE.getServiceId(), legacy))
                        .getErrorCode());
        assertFalse(properties.toString().contains(legacy));
    }

    /** 配置对象不把任何密钥输出到字符串表示。 */
    @Test
    void configurationToStringDoesNotLeakSecrets() {
        var properties = properties();

        assertFalse(properties.toString().contains(PIPELINE_TOKEN));
        assertFalse(properties.toString().contains(EVAL_TOKEN));
        assertTrue(properties.isSecureCookies());
    }

    /** 持有合法密钥但越界的调用方也必须被拒绝。 */
    @Test
    void scopeRejectsCallerFromAnotherService() {
        var guard = new InternalServiceGuard(properties());

        var exception =
                assertThrows(
                        HubException.class,
                        () ->
                                guard.require(
                                        InternalScope.PIPELINE_PROTOCOL,
                                        InternalCaller.EVAL_ENGINE.getServiceId(),
                                        EVAL_TOKEN));

        assertEquals(ErrorCode.FORBIDDEN, exception.getErrorCode());
        assertFalse(exception.getMessage().contains(EVAL_TOKEN));
    }

    /** 两个调用方都被允许的范围仍按各自密钥校验。 */
    @Test
    void sharedScopeStillRequiresMatchingToken() {
        var guard = new InternalServiceGuard(properties());

        assertEquals(
                InternalCaller.PIPELINE,
                guard.require(
                        InternalScope.AUTHORIZATION,
                        InternalCaller.PIPELINE.getServiceId(),
                        PIPELINE_TOKEN));
        assertEquals(
                ErrorCode.FORBIDDEN,
                assertThrows(
                                HubException.class,
                                () ->
                                        guard.require(
                                                InternalScope.AUTHORIZATION,
                                                InternalCaller.EVAL_ENGINE.getServiceId(),
                                                PIPELINE_TOKEN))
                        .getErrorCode());
    }
}
