package com.hub.controlplane.auth;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.controlplane.config.GovernanceProperties;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import org.junit.jupiter.api.Test;

/** 验证内部路径本身不授予权限，服务密钥缺失或不匹配时失败关闭。 */
class InternalServiceGuardTest {

    /** 未配置密钥和过短配置关闭内部入口，而非使用默认共享口令。 */
    @Test
    void missingAndShortConfigurationFailClosed() {
        var properties = new GovernanceProperties();
        var guard = new InternalServiceGuard(properties);
        assertEquals(
                ErrorCode.SERVICE_UNAVAILABLE,
                assertThrows(HubException.class, () -> guard.require("forged")).getErrorCode());
        properties.setInternalToken("short");
        assertEquals(
                ErrorCode.SERVICE_UNAVAILABLE,
                assertThrows(HubException.class, () -> guard.require("short")).getErrorCode());
        assertTrue(properties.isSecureCookies());
    }

    /** 配置完整时只接受受控服务密钥，不接受空头或伪造值。 */
    @Test
    void verifiesExactServiceIdentityWithoutLeakingSecret() {
        var properties = new GovernanceProperties();
        String secret = "test-only-service-secret-at-least-32-characters";
        properties.setInternalToken(secret);
        var guard = new InternalServiceGuard(properties);
        assertDoesNotThrow(() -> guard.require(secret));
        assertEquals(
                ErrorCode.FORBIDDEN,
                assertThrows(HubException.class, () -> guard.require(null)).getErrorCode());
        var exception = assertThrows(HubException.class, () -> guard.require("forged"));
        assertFalse(exception.getMessage().contains(secret));
        assertFalse(properties.toString().contains(secret));
    }
}
