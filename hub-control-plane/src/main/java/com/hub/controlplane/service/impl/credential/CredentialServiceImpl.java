package com.hub.controlplane.service.impl.credential;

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
                mapper.list(projectId, query, pageSize, (long) (page - 1) * pageSize),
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
                id,
                request.getName().trim(),
                request.getDescription(),
                request.getKind(),
                encrypted);
        audit(projectId, id, "CREDENTIAL_CREATED");

        return mapper.find(projectId, id).getMetadata();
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
        mapper.update(projectId, row);
        audit(projectId, id, "CREDENTIAL_REPLACED");

        return mapper.find(projectId, id).getMetadata();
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
        mapper.update(projectId, row);
        audit(projectId, id, "CREDENTIAL_STATUS_CHANGED");

        return mapper.find(projectId, id).getMetadata();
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
        mapper.update(projectId, row);
        audit(projectId, id, "CREDENTIAL_REWRAPPED");

        return mapper.find(projectId, id).getMetadata();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public CredentialVO validateReference(String projectId, String id) {
        access.require(projectId, Permission.CREDENTIAL_USE);
        var row = mapper.find(projectId, id);

        if (row.getMetadata().getStatus() != ManagedStatus.ACTIVE) {
            throw new HubException(ErrorCode.CONFLICT, "凭证已停用");
        }
        cipher.authenticate(projectId, id, row.getEncrypted());

        return row.getMetadata();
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
        var row = mapper.find(projectId, id);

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
        projects.audit(projectId, accounts.current().getId(), action, id);
    }
}
