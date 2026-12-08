package com.hub.clients.eval;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** 取密协议共享的 HMAC 编码，签名绑定任务、项目、租约和一次性请求。 */
public final class InferenceServiceSignature {

    /** 取密路径模板，不经公开网关。 */
    public static final String PATH = "/internal/v1/projects/{projectId}/inference-tasks/{taskId}/credential";

    /** 允许的请求时间偏差。 */
    public static final long MAX_AGE_SECONDS = 30;

    /** 禁止实例化。 */
    private InferenceServiceSignature() {}

    /**
     * 生成绑定所有权限边界的版本化签名。
     *
     * @param key 专用服务密钥。
     * @param project 项目标识。
     * @param task 任务标识。
     * @param lease 当前工作租约。
     * @param time 请求 UTC 秒。
     * @param nonce 一次性随机值。
     * @return 小写 HMAC SHA-256。
     */
    public static String sign(String key, String project, String task, String lease, long time, String nonce) {
        String message = String.join("\n", "hub-inference-credential-v1", "POST", project, task, lease,
                Long.toString(time), nonce);
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("取密签名不可用");
        }
    }

    /**
     * 校验有限时间窗口，先比较界限避免恶意整数溢出。
     *
     * @param epoch 请求时间。
     * @param now 当前时间。
     * @return 是否在允许窗口。
     */
    public static boolean current(long epoch, Instant now) {
        return epoch >= now.getEpochSecond() - MAX_AGE_SECONDS && epoch <= now.getEpochSecond() + MAX_AGE_SECONDS;
    }
}
