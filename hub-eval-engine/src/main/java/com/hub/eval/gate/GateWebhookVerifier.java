package com.hub.eval.gate;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.function.Function;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** 在解析 CI 输入前校验固定绑定、签名与可重试事件标识。 */
@Component
public class GateWebhookVerifier {

    /**
     * 验证来源绑定及当前请求的认证数据。
     *
     * @param binding 部署提供的可信绑定。
     * @param provider 路由声明的来源。
     * @param project 路由项目。
     * @param policy 路由策略。
     * @param http 原始 HTTP 请求。
     * @param body 原始请求字节。
     * @param now 认证时间。
     * @return 已认证的事件 ID。
     */
    public String verify(
            GateWebhookProperties.Binding binding, String provider, String project, String policy,
            HttpServletRequest http, byte[] body, Instant now) {
        if (binding == null || !provider.equals(binding.getProvider()) || !project.equals(binding.getProjectId())
                || !policy.equals(binding.getPolicyId()) || binding.getSecret() == null) {
            throw denied();
        }
        var headers = (Function<String, String>) http::getHeader;
        String secret = binding.getSecret();
        return switch (provider) {
            case "gitlab" -> gitlab(secret, headers, body, now);
            case "jenkins" -> jenkins(secret, http.getRequestURI(), headers, body, now);
            default -> throw denied();
        };
    }

    /**
     * 支持 GitLab 签名令牌及较早版本的固定 HTTPS 验证令牌。
     *
     * @param secret 独立的令牌。
     * @param headers 请求头访问器。
     * @param body 原始请求字节。
     * @param now 当前时间。
     * @return 已认证的事件 ID。
     */
    private String gitlab(String secret, Function<String, String> headers, byte[] body, Instant now) {
        if (secret.startsWith("whsec_")) {
            String delivery = event(headers.apply("webhook-id"));
            String timestamp = timestamp(headers.apply("webhook-timestamp"), now);
            String received = headers.apply("webhook-signature");
            if (received == null || received.length() > 1024) {
                throw denied();
            }
            try {
                byte[] key = Base64.getDecoder().decode(secret.substring(6));
                if (key.length < 32) {
                    throw denied();
                }
                String expected = "v1," + Base64.getEncoder().encodeToString(mac(key, delivery + "." + timestamp + ".", body));
                for (String signature : received.split(" ")) {
                    if (equal(expected, signature)) {
                        return delivery;
                    }
                }
            } catch (IllegalArgumentException exception) {
                throw denied();
            }
            throw denied();
        }
        if (secret.length() >= 32 && equal(secret, headers.apply("X-Gitlab-Token"))) {
            return event(headers.apply("X-Gitlab-Event-UUID"));
        }
        throw denied();
    }

    /**
     * 验证 Jenkins 作业发送的路径绑定 HMAC。
     *
     * @param secret 独立签名密钥。
     * @param path 精确请求路径。
     * @param headers 请求头访问器。
     * @param body 原始请求字节。
     * @param now 当前时间。
     * @return 已认证的事件 ID。
     */
    private String jenkins(
            String secret, String path, Function<String, String> headers, byte[] body, Instant now) {
        if (secret.length() < 32) {
            throw denied();
        }
        String delivery = event(headers.apply("X-Hub-Delivery"));
        String timestamp = timestamp(headers.apply("X-Hub-Timestamp"), now);
        String prefix = timestamp + "\n" + delivery + "\n" + path + "\n";
        String expected = "sha256=" + HexFormat.of().formatHex(mac(secret.getBytes(StandardCharsets.UTF_8), prefix, body));
        if (!equal(expected, headers.apply("X-Hub-Signature"))) {
            throw denied();
        }
        return delivery;
    }

    /**
     * 计算包含原始字节的 HMAC。
     *
     * @param key 签名密钥。
     * @param prefix 协议确定的字节前缀。
     * @param body 原始正文。
     * @return MAC 字节。
     */
    private byte[] mac(byte[] key, String prefix, byte[] body) {
        try {
            var signer = Mac.getInstance("HmacSHA256");
            signer.init(new SecretKeySpec(key, "HmacSHA256"));
            signer.update(prefix.getBytes(StandardCharsets.UTF_8));
            return signer.doFinal(body);
        } catch (GeneralSecurityException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "Webhook 签名算法不可用");
        }
    }

    /**
     * 验证时间处于允许的五分钟偏差中。
     *
     * @param value Unix 秒。
     * @param now 可信时间。
     * @return 用于签名的完整时间文本。
     */
    private String timestamp(String value, Instant now) {
        if (value == null || !value.matches("[0-9]{1,12}")) {
            throw denied();
        }
        long second = Long.parseLong(value);
        long actual = now.getEpochSecond();
        if (second < actual - 300 || second > actual + 300) {
            throw denied();
        }
        return value;
    }

    /**
     * 约束用于持久化防重放的标识。
     *
     * @param value 源端标识。
     * @return 可用标识。
     */
    private String event(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_-]{1,120}")) {
            throw denied();
        }
        return value;
    }

    /**
     * 使用恒定时间比较有效签名或固定令牌。
     *
     * @param expected 预期值。
     * @param received 请求值。
     * @return 是否匹配。
     */
    private boolean equal(String expected, String received) {
        return received != null && received.length() <= 1024 && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), received.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 返回固定认证失败信息。
     *
     * @return 不带请求头的错误。
     */
    private HubException denied() {
        return new HubException(ErrorCode.FORBIDDEN, "Webhook 身份或签名无效");
    }
}
