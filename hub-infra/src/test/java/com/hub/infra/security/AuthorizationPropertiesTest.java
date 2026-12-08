package com.hub.infra.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** 验证共享授权配置的强类型字段及密钥脱敏。 */
class AuthorizationPropertiesTest {

    /** 服务标识可读，但受控密钥不得出现在字符串输出中。 */
    @Test
    void toStringExcludesInternalToken() {
        var properties = new AuthorizationProperties();
        properties.setServiceId("hub-test");
        properties.setInternalToken("secret-service-token");
        assertTrue(properties.toString().contains("hub-test"));
        assertFalse(properties.toString().contains("secret-service-token"));
    }

    /** 验证多密钥窗口兼容旧出站配置，拒绝无效凭证且配置缺失时失败关闭。 */
    @Test
    void acceptsRotationWindowWithoutRevealingSecrets() {
        var old = "old-".repeat(10);
        var next = "new-".repeat(10);
        var properties = new AuthorizationProperties();
        properties.setInternalToken(old);
        properties.setInternalTokens(List.of(next, "short"));

        assertDoesNotThrow(() -> properties.requireInternalToken(old));
        assertDoesNotThrow(() -> properties.requireInternalToken(next));
        var rejection = assertThrows(ResponseStatusException.class, () -> properties.requireInternalToken("short"));
        assertEquals(403, rejection.getStatusCode().value());
        assertFalse(properties.toString().contains(old));
        assertFalse(properties.toString().contains(next));
        assertFalse(rejection.getMessage().contains(next));

        properties.setInternalToken("");
        properties.setInternalTokens(List.of("short"));
        assertEquals(503, assertThrows(ResponseStatusException.class,
                () -> properties.requireInternalToken(old)).getStatusCode().value());
    }
}
