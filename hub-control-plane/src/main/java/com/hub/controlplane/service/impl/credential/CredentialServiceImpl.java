package com.hub.controlplane.service.impl.credential;

import com.hub.controlplane.converter.credential.CredentialConverter;
import com.hub.controlplane.entity.credential.CredentialEntity;
import com.hub.controlplane.mapper.credential.CredentialMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.credential.CredentialCipher;
import com.hub.controlplane.service.credential.CredentialService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.bo.credential.CredentialRow;
import com.hub.core.dto.credential.CredentialWriteRequest;
import com.hub.core.dto.registry.ResourceStatusRequest;
import com.hub.core.dto.registry.RevisionRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.credential.CredentialVO;
import com.hub.core.vo.credential.VaultStatusVO;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 凭证权限、加密写入、修订号及审计在同一业务事务中完成。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class CredentialServiceImpl implements CredentialService {

    /** 项目权限。 */
    private final ProjectAccessService access;

    /** 当前账号。 */
    private final AccountService accounts;

    /** 安全数据访问。 */
    private final CredentialMapper mapper;

    /** 加密边界。 */
    private final CredentialCipher cipher;

    /** 不含秘密的项目审计。 */
    private final ProjectMapper projects;

    /** {@inheritDoc} */
    @Override
    public VaultStatusVO status(String projectId) {
        access.require(projectId, Permission.PROJECT_READ);
        return cipher.status();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<CredentialVO> list(
            String projectId,
            int page,
            int pageSize,
            String query) {
        access.require(projectId, Permission.PROJECT_READ);
        return new PageVO<>(
                CredentialConverter.metadata(
                        mapper.list(projectId, query, pageSize, (long) (page - 1) * pageSize)),
                mapper.count(projectId, query),
                page,
                pageSize);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public CredentialVO create(String projectId, CredentialWriteRequest request) {
        access.require(projectId, Permission.CREDENTIAL_MANAGE, true);
        String id = UUID.randomUUID().toString();
        var encrypted = cipher.encrypt(projectId, id, request.getSecret());
        mapper.insert(
                projectId,
                CredentialEntity.builder()
                        .id(id)
                        .projectId(projectId)
                        .name(request.getName().trim())
                        .description(request.getDescription())
                        .kind(request.getKind().name())
                        .keyId(encrypted.getKeyId())
                        .iv(encrypted.getIv())
                        .ciphertext(encrypted.getCiphertext())
                        .build());
        audit(projectId, id, "CREDENTIAL_CREATED");

        return metadata(projectId, id);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public CredentialVO replace(
            String projectId,
            String id,
            CredentialWriteRequest request) {
        var row = mutable(projectId, id, request.getExpectedRevision());
        row.getMetadata().setName(request.getName().trim());
        row.getMetadata().setDescription(request.getDescription());
        row.getMetadata().setKind(request.getKind());
        row.setEncrypted(cipher.encrypt(projectId, id, request.getSecret()));
        save(projectId, row);
        audit(projectId, id, "CREDENTIAL_REPLACED");

        return metadata(projectId, id);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public CredentialVO changeStatus(
            String projectId,
            String id,
            ResourceStatusRequest request) {
        var row = mutable(projectId, id, request.getExpectedRevision());
        row.getMetadata().setStatus(request.getStatus());
        save(projectId, row);
        audit(projectId, id, "CREDENTIAL_STATUS_CHANGED");

        return metadata(projectId, id);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public CredentialVO rewrap(
            String projectId,
            String id,
            RevisionRequest request) {
        var row = mutable(projectId, id, request.getExpectedRevision());
        row.setEncrypted(cipher.rewrap(projectId, id, row.getEncrypted()));
        save(projectId, row);
        audit(projectId, id, "CREDENTIAL_REWRAPPED");

        return metadata(projectId, id);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public CredentialVO validateReference(String projectId, String id) {
        access.require(projectId, Permission.CREDENTIAL_USE);
        var row = required(projectId, id);

        if (row.getMetadata().getStatus() != ManagedStatus.ACTIVE) {
            throw new HubException(ErrorCode.CONFLICT, "凭证已停用");
        }
        cipher.authenticate(projectId, id, row.getEncrypted());

        return row.getMetadata();
    }

    /**
     * 使用安全投影读取响应，查询本身不获取秘密列。
     *
     * @param projectId 项目。
     * @param id 凭证标识。
     * @return 固定掩码元数据。
     */
    private CredentialVO metadata(String projectId, String id) {
        return mapper.metadata(projectId, id)
                .map(CredentialConverter::metadata)
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "凭证引用不存在"));
    }

    /**
     * 受控内部路径读取并恢复认证密文，不改变公开接口边界。
     *
     * @param projectId 项目。
     * @param id 凭证标识。
     * @return 持锁密文载体。
     */
    private CredentialRow required(String projectId, String id) {
        return mapper.find(projectId, id)
                .map(CredentialConverter::row)
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "凭证引用不存在"));
    }

    /**
     * 按原修订号保存，并在服务事务内识别并发冲突。
     *
     * @param projectId 项目。
     * @param row 已完成业务校验的内部载体。
     */
    private void save(String projectId, CredentialRow row) {
        if (mapper.update(projectId, CredentialConverter.entity(projectId, row)) != 1) {
            throw new HubException(ErrorCode.CONFLICT, "凭证已被修改，请刷新后重试");
        }
    }

    /**
     * 锁定项目与凭证并检查修订，避免归档及并发覆盖。
     *
     * @param projectId 项目。
     * @param id 引用。
     * @param revision 期望修订。
     * @return 锁定内部行。
     */
    private CredentialRow mutable(
            String projectId,
            String id,
            long revision) {
        access.require(projectId, Permission.CREDENTIAL_MANAGE, true);
        var row = required(projectId, id);

        if (revision < 1 || revision != row.getMetadata().getRevision()) {
            throw new HubException(ErrorCode.CONFLICT, "凭证已被修改，请刷新后重试");
        }

        return row;
    }

    /**
     * 在当前事务追加无秘密审计。
     *
     * @param projectId 项目。
     * @param id 引用。
     * @param action 受控操作。
     */
    private void audit(
            String projectId,
            String id,
            String action) {
        projects.audit(
                projectId, UUID.randomUUID().toString(), accounts.current().getId(), action, id);
    }
}
