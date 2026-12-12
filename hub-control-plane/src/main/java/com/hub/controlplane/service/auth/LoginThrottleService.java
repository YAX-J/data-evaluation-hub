package com.hub.controlplane.service.auth;

import com.hub.controlplane.mapper.auth.LoginAttemptMapper;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 数据库原子窗口限制登录尝试，避免多实例绕过及 BCrypt 计算被无限触发。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class LoginThrottleService {

    /** 控制面专有计数表。 */
    private final LoginAttemptMapper attempts;

    /**
     * 每个登录标识每分钟最多二十次，每个直连来源每分钟最多六十次。
     *
     * @param login 登录标识。
     * @param remoteAddress Servlet 容器观测到的来源，不信任外部转发头。
     */
    @Transactional
    public void acquire(String login, String remoteAddress) {
        attempts.clearExpired();
        String message = "登录尝试过于频繁，请稍后重试";
        limit("account:" + hash(login.trim().toLowerCase(Locale.ROOT)), 20, message);
        limit("source:" + hash(remoteAddress), 60, message);
    }

    /**
     * 限制每个直连来源每分钟最多十次注册尝试，注册写入失败时仍保留已计数的尝试。
     *
     * @param remoteAddress Servlet 容器观测到的请求来源。
     */
    @Transactional
    public void acquireRegistration(String remoteAddress) {
        attempts.clearExpired();
        // 作用域前缀与 64 位哈希合计须适配 scope_hash 的 80 字符上限。
        limit("register:" + hash(remoteAddress), 10, "注册尝试过于频繁，请稍后重试");
    }

    /**
     * 使用单条 UPSERT 串行更新窗口，不采用先查后写。
     *
     * @param key 已哈希作用域。
     * @param maximum 每分钟上限。
     * @param message 超过限制时的用户提示。
     */
    private void limit(String key, int maximum, String message) {
        int attempts = this.attempts.acquire(key);

        if (attempts > maximum) {
            throw new HubException(ErrorCode.RATE_LIMITED, message);
        }
    }

    /**
     * 只保存标识哈希，避免限流表成为个人信息副本。
     *
     * @param value 登录标识或来源地址。
     * @return SHA-256 小写十六进制。
     */
    private String hash(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前运行时缺少 SHA-256", exception);
        }
    }
}
