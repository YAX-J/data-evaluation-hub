package com.hub.controlplane.service.impl.registry;

import com.hub.controlplane.converter.registry.PluginConverter;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.registry.PluginMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.registry.PluginCatalogService;
import com.hub.controlplane.service.registry.PluginSchemaValidator;
import com.hub.controlplane.service.registry.PluginService;
import com.hub.core.dto.registry.PluginRegisterRequest;
import com.hub.core.dto.registry.PluginValidateRequest;
import com.hub.core.dto.registry.ResourceStatusRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.enums.Permission;
import com.hub.core.enums.PluginKind;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.registry.PluginCatalogEntryVO;
import com.hub.core.vo.registry.PluginVO;
import com.hub.core.vo.registry.SchemaValidationVO;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 项目登记固定元信息，启用与使用前验证真实执行服务契约。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class PluginServiceImpl implements PluginService {

    /** 项目授权。 */
    private final ProjectAccessService access;

    /** 当前主体。 */
    private final AccountService accounts;

    /** 登记数据。 */
    private final PluginMapper mapper;

    /** 实际执行目录。 */
    private final PluginCatalogService runtime;

    /** 离线校验。 */
    private final PluginSchemaValidator schemas;

    /** 审计记录。 */
    private final ProjectMapper projects;

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PluginVO reference(String projectId, String id) {
        access.require(projectId, Permission.PROJECT_READ);
        var snapshot = required(projectId, id);
        access.require(
                projectId,
                snapshot.getKind() == PluginKind.OPERATOR
                        ? Permission.PIPELINE_WRITE
                        : Permission.EVAL_WRITE);

        if (snapshot.getStatus() != ManagedStatus.ACTIVE) {
            throw new HubException(ErrorCode.CONFLICT, "插件登记已停用");
        }
        requireRuntime(snapshot);

        return snapshot;
    }

    /** {@inheritDoc} */
    @Override
    public List<PluginCatalogEntryVO> catalog(String projectId) {
        access.require(projectId, Permission.PROJECT_READ);
        return runtime.list();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<PluginVO> list(
            String projectId,
            int page,
            int pageSize,
            String query) {
        access.require(projectId, Permission.PROJECT_READ);
        return new PageVO<>(
                PluginConverter.views(
                        mapper.list(projectId, query, pageSize, (long) (page - 1) * pageSize)),
                mapper.count(projectId, query),
                page,
                pageSize);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public PluginVO register(String projectId, PluginRegisterRequest request) {
        access.require(projectId, Permission.PLUGIN_MANAGE, true);
        var entry =
                runtime.list().stream()
                        .filter(
                                catalogEntry ->
                                        catalogEntry.getExecutionService()
                                                        == request.getExecutionService()
                                                && catalogEntry.getDescriptor().getKind()
                                                        == request.getKind()
                                                && catalogEntry
                                                        .getDescriptor()
                                                        .getPluginId()
                                                        .equals(request.getPluginId())
                                                && catalogEntry
                                                        .getDescriptor()
                                                        .getVersion()
                                                        .equals(request.getVersion()))
                        .findFirst()
                        .orElseThrow(() -> new HubException(ErrorCode.CONFLICT, "选定插件版本当前未部署"));

        if (!entry.getFingerprint().equals(request.getFingerprint())) {
            throw new HubException(ErrorCode.CONFLICT, "插件目录已变化，请重新选择");
        }

        String id = UUID.randomUUID().toString();
        mapper.insert(projectId, PluginConverter.entity(projectId, id, entry));
        projects.audit(
                projectId,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "PLUGIN_REGISTERED",
                id);

        return required(projectId, id);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public PluginVO changeStatus(
            String projectId,
            String id,
            ResourceStatusRequest request) {
        access.require(projectId, Permission.PLUGIN_MANAGE, true);
        var snapshot = required(projectId, id);

        if (snapshot.getRevision() != request.getExpectedRevision()) {
            throw new HubException(ErrorCode.CONFLICT, "插件状态已变化，请刷新后重试");
        }
        if (request.getStatus() == ManagedStatus.ACTIVE) {
            requireRuntime(snapshot);
        }
        if (mapper.status(projectId, id, request.getStatus(), request.getExpectedRevision()) != 1) {
            throw new HubException(ErrorCode.CONFLICT, "插件状态已变化，请刷新后重试");
        }
        projects.audit(
                projectId,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "PLUGIN_STATUS_CHANGED",
                id);

        return required(projectId, id);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public SchemaValidationVO validate(
            String projectId,
            String id,
            PluginValidateRequest request) {
        access.require(projectId, Permission.PROJECT_READ);
        var snapshot = required(projectId, id);

        if (snapshot.getStatus() != ManagedStatus.ACTIVE) {
            throw new HubException(ErrorCode.CONFLICT, "插件登记已停用");
        }
        requireRuntime(snapshot);

        return schemas.validate(snapshot.getConfigSchema(), request.getParameters());
    }

    /**
     * 在服务边界转换实体并保留原有不存在错误。
     *
     * @param projectId 项目。
     * @param id 插件登记标识。
     * @return 冻结插件视图。
     */
    private PluginVO required(String projectId, String id) {
        return PluginConverter.view(mapper.find(projectId, id))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "插件登记不存在"));
    }

    /**
     * 拒绝运行时缺失、版本声明漂移和错误执行服务。
     *
     * @param snapshot 冻结登记。
     */
    private void requireRuntime(PluginVO snapshot) {
        boolean matches =
                runtime.list().stream()
                        .anyMatch(
                                catalogEntry ->
                                        catalogEntry.getExecutionService()
                                                        == snapshot.getExecutionService()
                                                && catalogEntry.getDescriptor().getKind()
                                                        == snapshot.getKind()
                                                && catalogEntry
                                                        .getDescriptor()
                                                        .getPluginId()
                                                        .equals(snapshot.getPluginId())
                                                && catalogEntry
                                                        .getDescriptor()
                                                        .getVersion()
                                                        .equals(snapshot.getVersion())
                                                && catalogEntry
                                                        .getFingerprint()
                                                        .equals(snapshot.getFingerprint()));

        if (!matches) {
            throw new HubException(ErrorCode.CONFLICT, "登记与执行服务契约不一致，请检查插件部署");
        }
    }
}
