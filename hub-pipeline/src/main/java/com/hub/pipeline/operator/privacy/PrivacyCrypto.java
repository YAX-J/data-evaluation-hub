package com.hub.pipeline.operator.privacy;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 使用服务端密钥产生项目隔离的 HMAC 或可逆认证密文。 */
@Component
public class PrivacyCrypto {

    /** 固定部署密钥，不参与插件参数、描述或日志。 */
    private final byte[] masterKey;

    /**
     * 加载由受控配置提供的 32 字节 Base64 密钥。
     *
     * @param encoded 可选部署密钥，无密钥时只允许掩码和丢弃。
     */
    public PrivacyCrypto(@Value("${hub.pipeline.privacy.master-key:}") String encoded) {
        try {
            masterKey = encoded.isBlank() ? new byte[0] : Base64.getDecoder().decode(encoded);

            if (!encoded.isBlank() && masterKey.length != 32) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("脱敏部署密钥必须提供 32 字节的 Base64 编码");
        }
    }

    /** 检查当前执行环境是否可运行需要密钥的模式。 */
    void requireKey() {
        if (masterKey.length != 32) {
            throw failure();
        }
    }

    /**
     * 用项目和类型隔离同一原值，认证加密保持执行重试的确定性。 GCM 的 nonce 在独立派生密钥下从完整原值计算，同一密钥只会为同一原值重用该 nonce。
     *
     * @param projectId 项目。
     * @param type 已识别的规则类型。
     * @param value 敏感子串。
     * @param reversible 是否生成可逆认证密文。
     * @return H1 或 E1 格式的十六进制标记。
     */
    String protect(
            String projectId,
            String type,
            String value,
            boolean reversible) {
        requireKey();

        try {
            byte[] input = bytes(value);

            if (!reversible) {
                return "H1:" + HexFormat.of().formatHex(mac(key("digest", projectId, type), input));
            }

            byte[] nonce = Arrays.copyOf(mac(key("nonce", projectId, type), input), 12);
            var cipher = cipher(Cipher.ENCRYPT_MODE, projectId, type, nonce);
            var encrypted = cipher.doFinal(input);

            return "E1:"
                    + HexFormat.of()
                            .formatHex(
                                    ByteBuffer.allocate(nonce.length + encrypted.length)
                                            .put(nonce)
                                            .put(encrypted)
                                            .array());
        } catch (GeneralSecurityException exception) {
            throw failure();
        }
    }

    /**
     * 在受信服务内验证并恢复认证密文，不作为公开 API 暴露。
     *
     * @param projectId 原项目。
     * @param type 原字段类型。
     * @param encoded E1 后的十六进制内容。
     * @return 认证后的原始字节。
     */
    byte[] recover(
            String projectId,
            String type,
            String encoded) {
        requireKey();

        try {
            byte[] value = HexFormat.of().parseHex(encoded);

            if (value.length < 28) {
                throw failure();
            }

            return cipher(Cipher.DECRYPT_MODE, projectId, type, Arrays.copyOf(value, 12))
                    .doFinal(value, 12, value.length - 12);
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw failure();
        }
    }

    /**
     * 准备绑定项目和字段类型的认证加密器。
     *
     * @param mode 加密或解密。
     * @param projectId 项目。
     * @param type 字段类型。
     * @param nonce 当前密文的随机数。
     * @return 已初始化的加密器。
     * @throws GeneralSecurityException 算法或认证失败。
     */
    private Cipher cipher(
            int mode,
            String projectId,
            String type,
            byte[] nonce)
            throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(
                mode,
                new SecretKeySpec(key("encrypt", projectId, type), "AES"),
                new GCMParameterSpec(128, nonce));

        return cipher;
    }

    /**
     * 派生用途、项目和类型独立的密钥。
     *
     * @param purpose 固定用途。
     * @param projectId 项目。
     * @param type 字段类型。
     * @return 256 位派生密钥。
     * @throws GeneralSecurityException HMAC 算法不可用。
     */
    private byte[] key(
            String purpose,
            String projectId,
            String type)
            throws GeneralSecurityException {
        return mac(masterKey, bytes("hub-pii-v1:" + purpose + ":" + type + ":" + projectId));
    }

    /**
     * 执行 HMAC-SHA256。
     *
     * @param key 当前用途密钥。
     * @param value 输入字节。
     * @return 256 位摘要。
     * @throws GeneralSecurityException 算法或密钥不可用。
     */
    private byte[] mac(byte[] key, byte[] value) throws GeneralSecurityException {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));

        return mac.doFinal(value);
    }

    /**
     * 统一使用 UTF-8。
     *
     * @param value 待编码文本。
     * @return 字节。
     */
    private byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 返回不含输入或密钥材料的错误。
     *
     * @return 安全领域错误。
     */
    private HubException failure() {
        return new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_PRIVACY_CRYPTO_UNAVAILABLE");
    }
}
