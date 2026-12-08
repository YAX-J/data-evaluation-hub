package com.hub.controlplane.service.credential;

import com.hub.controlplane.config.VaultProperties;
import com.hub.core.bo.credential.EncryptedSecret;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.credential.VaultStatusVO;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

/** AES-256-GCM 托管；AAD 绑定项目、引用及密钥标识，不绑定可变元数据。 */
@Service
@EnableConfigurationProperties(VaultProperties.class)
public class CredentialCipher {

    /** 当前部署配置，不输出内容。 */
    private final VaultProperties properties;

    /** 系统安全随机源。 */
    private final SecureRandom random = new SecureRandom();

    /**
     * 初始化并检查显式启用的配置，配置错误拒绝启动。
     *
     * @param properties 部署配置。
     */
    public CredentialCipher(VaultProperties properties) {
        this.properties = properties;

        if (properties.isEnabled()) {
            if (properties.getActiveKeyId() == null
                    || !properties.getActiveKeyId().matches("[A-Za-z0-9._-]{1,64}")) {
                throw unavailable();
            }
            for (String id : properties.getKeys().keySet()) {
                if (properties.getKeys().get(id) == null
                        || properties.getKeys().get(id).isBlank()) {
                    continue;
                }

                byte[] key = key(id);
                Arrays.fill(key, (byte) 0);
            }
            byte[] active = key(properties.getActiveKeyId());
            Arrays.fill(active, (byte) 0);
        }
    }

    /**
     * 返回安全可用状态。
     *
     * @return 不含密钥标识和值的状态。
     */
    public VaultStatusVO status() {
        if (!properties.isEnabled()) {
            return new VaultStatusVO(false, false);
        }

        try {
            byte[] bytes = key(properties.getActiveKeyId());
            Arrays.fill(bytes, (byte) 0);

            return new VaultStatusVO(true, true);
        } catch (HubException exception) {
            return new VaultStatusVO(true, false);
        }
    }

    /**
     * 加密新秘密；临时 UTF-8 字节及时清理。
     *
     * @param projectId 项目。
     * @param id 稳定引用。
     * @param secret 秘密。
     * @return 认证密文。
     */
    public EncryptedSecret encrypt(
            String projectId,
            String id,
            String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);

        try {
            return encryptBytes(projectId, id, bytes);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /**
     * 使用当前活动密钥重新加密，不向调用方返回明文。
     *
     * @param projectId 项目。
     * @param id 稳定引用。
     * @param source 原密文。
     * @return 使用新随机 IV 的新密文。
     */
    public EncryptedSecret rewrap(
            String projectId,
            String id,
            EncryptedSecret source) {
        byte[] plaintext =
                crypt(
                        Cipher.DECRYPT_MODE,
                        projectId,
                        id,
                        source.getKeyId(),
                        source.getIv(),
                        source.getCiphertext());

        try {
            return encryptBytes(projectId, id, plaintext);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    /**
     * 检查引用使用所需主密钥仍然可用。
     *
     * @param source 已保存载荷。
     */
    public void requireKey(EncryptedSecret source) {
        byte[] bytes = key(source.getKeyId());
        Arrays.fill(bytes, (byte) 0);
    }

    /**
     * 认证已有密文，临时明文立即清零，不离开加密服务。
     *
     * @param projectId 项目。
     * @param id 引用。
     * @param source 认证载荷。
     */
    public void authenticate(
            String projectId,
            String id,
            EncryptedSecret source) {
        byte[] bytes =
                crypt(
                        Cipher.DECRYPT_MODE,
                        projectId,
                        id,
                        source.getKeyId(),
                        source.getIv(),
                        source.getCiphertext());
        Arrays.fill(bytes, (byte) 0);
    }

    /**
     * 为已完成任务租约和专用身份验证的内部通道解密。
     *
     * @param projectId 项目。
     * @param id 凭证引用。
     * @param source 已锁定的密文修订。
     * @return 需要由内部调用方立即清理的明文字节。
     */
    public byte[] decryptForInference(String projectId, String id, EncryptedSecret source) {
        return crypt(Cipher.DECRYPT_MODE, projectId, id,
                source.getKeyId(), source.getIv(), source.getCiphertext());
    }

    /**
     * 加密已有秘密字节，每次独立产生初始化向量。
     *
     * @param projectId 项目。
     * @param id 引用。
     * @param plaintext 临时秘密。
     * @return 认证密文。
     */
    private EncryptedSecret encryptBytes(
            String projectId,
            String id,
            byte[] plaintext) {
        byte[] iv = new byte[12];
        random.nextBytes(iv);
        String keyId = properties.getActiveKeyId();

        return new EncryptedSecret(
                keyId, iv, crypt(Cipher.ENCRYPT_MODE, projectId, id, keyId, iv, plaintext));
    }

    /**
     * 执行认证加解密，任何失败统一关闭托管操作。
     *
     * @param mode 加密或解密。
     * @param projectId 项目。
     * @param id 引用。
     * @param keyId 密钥标识。
     * @param iv 初始化向量。
     * @param input 输入字节。
     * @return 输出字节，不可用于 HTTP 响应。
     */
    private byte[] crypt(
            int mode,
            String projectId,
            String id,
            String keyId,
            byte[] iv,
            byte[] input) {
        byte[] bytes = key(keyId);

        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(bytes, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(
                    ("vault-v1\0" + projectId + "\0" + id + "\0" + keyId)
                            .getBytes(StandardCharsets.UTF_8));

            return cipher.doFinal(input);
        } catch (GeneralSecurityException | IllegalArgumentException exception) {
            throw unavailable();
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /**
     * 校验部署主密钥；禁用或缺失时不降级。
     *
     * @param id 密钥标识。
     * @return 临时密钥字节，调用方必须清零。
     */
    private byte[] key(String id) {
        if (!properties.isEnabled()) {
            throw unavailable();
        }

        try {
            if (id == null || !id.matches("[A-Za-z0-9._-]{1,64}")) {
                throw unavailable();
            }

            String encoded = properties.getKeys().get(id);
            byte[] bytes = Base64.getDecoder().decode(Objects.requireNonNull(encoded));

            if (bytes.length != 32) {
                Arrays.fill(bytes, (byte) 0);
                throw unavailable();
            }

            return bytes;
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw unavailable();
        }
    }

    /**
     * 创建不会泄露底层加密细节的异常。
     *
     * @return 安全错误。
     */
    private HubException unavailable() {
        return new HubException(ErrorCode.SERVICE_UNAVAILABLE, "凭证托管不可用，请检查部署密钥配置或密文完整性");
    }
}
