package com.hub.eval.service.sut;

import com.hub.core.enums.SutCapability;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import java.util.Set;
import java.util.List;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.dto.sut.InferenceRunRequest;
import com.hub.core.dto.sut.InferenceSubmission;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.dto.sut.SutRegistrationRequest;
import com.hub.core.enums.CredentialKind;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.enums.Permission;
import com.hub.core.enums.PluginKind;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.sut.SutRegistrationVO;
import com.hub.core.vo.sut.SutConnectionVO;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import com.hub.eval.scheduler.InferenceRateLimiter;
import com.hub.eval.sut.GrpcSutAdapter;
import com.hub.eval.sut.SutAdapters;
import com.hub.eval.sut.SutEndpointPolicy;
import com.hub.eval.sut.SutFingerprint;
import com.hub.infra.security.AuthorizationProperties;
import com.hub.infra.security.ProjectAuthorizationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/** 项目级 SUT 管理和推理任务提交。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class SutRegistryService {

    /** 项目级版本仓库。 */
    private final SutRegistryMapper registry;

    /** 已部署适配器。 */
    private final SutAdapters adapters;

    /** 对同项目出站探测的限流。 */
    private final InferenceRateLimiter rateLimiter;

    /** 可复用的登记地址边界。 */
    private final SutEndpointPolicy endpoints;

    /** 控制面接口。 */
    private final ControlPlaneClient control;

    /** 服务授权配置。 */
    private final AuthorizationProperties authorization;

    /**
     * 分页读取已授权项目的 SUT。
     *
     * @param project 项目。
     * @param page 页码。
     * @param size 页大小。
     * @param query 版本或名称查询。
     * @param http 当前已授权请求。
     * @return 项目登记页。
     */
    public PageVO<SutRegistrationVO> list(String project, int page, int size, String query, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        return new PageVO<>(registry.list(project, query, (long) (page - 1) * size, size),
                registry.count(project, query), page, size);
    }

    /**
     * 读取项目内的一项固定登记。
     *
     * @param project 项目。
     * @param id 登记标识。
     * @param http 当前已授权请求。
     * @return 项目登记。
     */
    public SutRegistrationVO get(String project, String id, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        return registry.find(project, id).orElseThrow(this::missing);
    }

    /**
     * 在创建父任务之前验证同项目登记的版本。
     *
     * @param project 当前项目。
     * @param id 被测版本标识。
     * @param commitSha 本次发布提交。
     * @param http 已授权的评测请求。
     */
    public void requireReleaseVersion(String project, String id, String commitSha, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        var target = registry.find(project, id).orElseThrow(this::missing);
        if (!commitSha.equals(target.getVersion()) || target.getStatus() != ManagedStatus.ACTIVE) {
            throw new HubException(ErrorCode.CONFLICT, "发布提交必须与已启用的被测服务版本一致");
        }
    }

    /**
     * 校验网络范围、项目凭证和适配器后创建不可变版本。
     *
     * @param project 项目。
     * @param request 登记请求。
     * @param http 当前已授权请求。
     * @return 登记版本。
     */
    public SutRegistrationVO register(String project, @Valid SutRegistrationRequest request, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.SUT_WRITE);
        if (!adapters.contains(request.getAdapterId())) {
            var plugin = control.pluginReference(
                    authorization.getInternalToken(), http.getHeader("Cookie"), project, request.getAdapterId());
            if (plugin == null || plugin.getKind() != PluginKind.ADAPTER) {
                throw new HubException(ErrorCode.INVALID_ARGUMENT, "项目插件不是被测对象适配器");
            }
            request.setAdapterId(plugin.getPluginId());
        }
        var reference = request.getCredentialRef();
        if (reference != null && reference.isBlank()) {
            request.setCredentialRef(null);
        } else if (reference != null && !reference.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "凭证引用格式不合法");
        }
        var config = new SutConfig(project, request.getVersion().strip(), request.getEndpoint(),
                request.getCredentialRef(), request.getConfig());
        adapters.validate(request.getAdapterId(), config);
        if (config.getCredentialRef() != null) {
            var credential = control.credentialReference(
                    authorization.getInternalToken(), http.getHeader("Cookie"), project, config.getCredentialRef());
            if (credential == null || credential.getKind() == CredentialKind.SECRET) {
                throw new HubException(ErrorCode.INVALID_ARGUMENT, "推理需要 API_KEY 或 BEARER_TOKEN 凭证");
            }
        }
        try {
            return registry.insert(project, UUID.randomUUID().toString(), request);
        } catch (DuplicateKeyException exception) {
            throw new HubException(ErrorCode.CONFLICT, "同名被测对象版本已登记");
        }
    }

    /**
     * 停用或启用版本，不修改模型、端点或调用配置。
     *
     * @param project 项目。
     * @param id 登记标识。
     * @param status 目标状态。
     * @param http 当前已授权请求。
     * @return 持久化后的版本。
     */
    public SutRegistrationVO status(String project, String id, ManagedStatus status, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.SUT_WRITE);
        return registry.setEnabled(project, id, status == ManagedStatus.ACTIVE).orElseThrow(this::missing);
    }

    /**
     * 在授权和目标网络检查后探测实际传输连通性。
     *
     * @param project 项目。
     * @param id 已登记版本。
     * @param http 当前已授权请求。
     * @return 当前连接状态。
     */
    public SutConnectionVO probe(String project, String id, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.SUT_WRITE);
        var target = registry.find(project, id).orElseThrow(this::missing);
        if (target.getStatus() != ManagedStatus.ACTIVE) {
            throw new HubException(ErrorCode.CONFLICT, "被测对象版本已停用");
        }
        var config = config(project, target);
        adapters.validate(target.getAdapterId(), config);
        rateLimiter.acquire(project, id);
        return endpoints.probe(config, adapters.require(target.getAdapterId()) instanceof GrpcSutAdapter);
    }

    /**
     * 将经过 RBAC 校验的固定版本交给 D1 调度服务。
     *
     * @param project 项目。
     * @param key 请求幂等键。
     * @param request 固定版本和运行选项。
     * @param http 当前已授权请求。
     * @return 调度回执。
     */
    public TaskRunVO submit(String project, String key, @Valid InferenceRunRequest request, HttpServletRequest http) {
        return submitBound(project, key, request, null, null, null, http);
    }

    /**
     * 为套件评测提交具有稳定父任务关联的被测版本。
     *
     * @param project 项目。
     * @param key 子任务幂等键。
     * @param request 固定推理参数。
     * @param suiteId 固定套件。
     * @param evalRunId 聚合任务。
     * @param samplePercent 取样百分比。
     * @param http 已授权用户请求。
     * @return 真实控制面任务。
     */
    public TaskRunVO submitBound(
            String project, String key, InferenceRunRequest request, String suiteId,
            String evalRunId, Integer samplePercent, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        if (key == null || key.isBlank() || key.length() > 128) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "推理任务需要有效的幂等键");
        }
        var target = registry.find(project, request.getTargetId()).orElseThrow(this::missing);
        if (target.getStatus() != ManagedStatus.ACTIVE) {
            throw new HubException(ErrorCode.CONFLICT, "被测对象版本已停用");
        }
        var config = config(project, target);
        adapters.validate(target.getAdapterId(), config);
        if (request.getCommitSha() != null && !request.getCommitSha().equals(target.getVersion())) {
            throw new HubException(ErrorCode.CONFLICT, "发布提交必须与登记的被测服务版本一致");
        }
        String hash = adapters.require(target.getAdapterId()).canonicalConfigHash(config);
        return control.submitInference(authorization.getInternalToken(), project, http.getHeader("Cookie"),
                http.getHeader("X-XSRF-TOKEN"), inferenceKey(key),
                new InferenceSubmission(request, config.getCredentialRef(), hash, suiteId, evalRunId, samplePercent));
    }

    /**
     * 生成控制面提交键，恢复流程用相同规则识别已接收的任务。
     *
     * @param key 评测服务内的原始幂等键。
     * @return 控制面接受的任务幂等键。
     */
    public static String inferenceKey(String key) {
        return "sut-inference:" + SutFingerprint.hash(key);
    }

    /**
     * 将已登记版本转换为核心调用契约。
     *
     * @param project 项目。
     * @param target 已隔离查询的被测对象。
     * @return 固定调用配置。
     */
    public static SutConfig config(String project, SutRegistrationVO target) {
        return new SutConfig(project, target.getVersion(), target.getEndpoint(), target.getCredentialRef(),
                target.getConfig(), target.getId());
    }

    /**
     * 对本项目查不到的版本返回统一错误。
     *
     * @return 资源错误。
     */
    private HubException missing() {
        return new HubException(ErrorCode.NOT_FOUND, "项目被测对象版本不存在");
    }

    /**
     * 逐个校验项目目标的适配器能力。
     *
     * @param project 项目标识。
     * @param targets 被测对象。
     * @param required 所需能力。
     * @param http 已认证请求。
     */
    public void requireCapabilities(String project, List<String> targets, Set<SutCapability> required,
            HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        for (String id : targets) {
            var target = registry.find(project, id).orElseThrow(this::missing);
            if ((required.contains(SutCapability.STREAM) && Boolean.FALSE.equals(target.getConfig().get("stream")))
                    || !(adapters.require(target.getAdapterId()) instanceof PluginDescriptorProvider provider)
                    || !provider.descriptor().getSutCapabilities().containsAll(required)) {
                throw new HubException(ErrorCode.SUT_CAPABILITY_MISMATCH, "被测适配器缺少套件要求的推理能力");
            }
        }
    }
}
