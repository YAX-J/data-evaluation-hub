package com.hub.controlplane.service.auth;

import com.hub.controlplane.config.GovernanceProperties;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 内部调用额外校验受控服务凭证；不能仅凭内部路径或用户会话信任调用方。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class InternalServiceGuard {

    /** 从部署环境注入的服务密钥。 */
    private final GovernanceProperties properties;

    /**
     * 使用恒定时间比较校验内部服务密钥，未配置时关闭内部授权入口。
     *
     * @param actual 请求服务密钥。
     */
    public void require(String actual) {
        var expected = properties.getInternalToken();

        if (expected == null || expected.length() < 32) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "内部授权尚未配置");
        }
        if (actual == null
                || !MessageDigest.isEqual(
                        expected.getBytes(StandardCharsets.UTF_8),
                        actual.getBytes(StandardCharsets.UTF_8))) {
            throw new HubException(ErrorCode.FORBIDDEN, "内部服务身份无效");
        }
    }
}
