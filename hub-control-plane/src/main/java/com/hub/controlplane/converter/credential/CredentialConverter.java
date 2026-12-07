package com.hub.controlplane.converter.credential;

import com.hub.controlplane.entity.credential.CredentialEntity;
import com.hub.core.bo.credential.CredentialRow;
import com.hub.core.bo.credential.EncryptedSecret;
import com.hub.core.enums.CredentialKind;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.vo.credential.CredentialVO;
import java.util.List;

/** 凭证数据库实体转换，任何公开视图保持固定掩码。 */
public final class CredentialConverter {

    /** 无状态转换器不允许实例化。 */
    private CredentialConverter() {}

    /**
     * 从安全元数据投影恢复固定掩码视图，绝不从密文派生展示内容。
     *
     * @param entity 数据库实体。
     * @return 固定掩码元数据。
     */
    public static CredentialVO metadata(CredentialEntity entity) {
        return new CredentialVO(
                entity.getId(),
                entity.getName(),
                entity.getDescription(),
                CredentialKind.valueOf(entity.getKind()),
                ManagedStatus.valueOf(entity.getStatus()),
                entity.getRevision(),
                "********",
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    /**
     * 转换安全元数据分页。
     *
     * @param entities 明确排除秘密列的实体页。
     * @return 固定掩码视图页。
     */
    public static List<CredentialVO> metadata(List<CredentialEntity> entities) {
        return entities.stream().map(CredentialConverter::metadata).toList();
    }

    /**
     * 恢复仅用于服务内部认证和重包的密文载体。
     *
     * @param entity 已持锁读取的完整实体。
     * @return 内部密文载体，不作为公开响应。
     */
    public static CredentialRow row(CredentialEntity entity) {
        return new CredentialRow(
                metadata(entity),
                new EncryptedSecret(entity.getKeyId(), entity.getIv(), entity.getCiphertext()));
    }

    /**
     * 将业务已加密的内部载体转换为数据库实体。
     *
     * @param projectId 经过授权的项目。
     * @param row 内部密文和元数据。
     * @return 受修订号保护的实体。
     */
    public static CredentialEntity entity(String projectId, CredentialRow row) {
        var metadata = row.getMetadata();
        var encrypted = row.getEncrypted();

        return CredentialEntity.builder()
                .id(metadata.getId())
                .projectId(projectId)
                .name(metadata.getName())
                .description(metadata.getDescription())
                .kind(metadata.getKind().name())
                .status(metadata.getStatus().name())
                .revision(metadata.getRevision())
                .keyId(encrypted.getKeyId())
                .iv(encrypted.getIv())
                .ciphertext(encrypted.getCiphertext())
                .build();
    }
}
