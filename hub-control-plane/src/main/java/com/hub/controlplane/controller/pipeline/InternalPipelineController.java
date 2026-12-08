package com.hub.controlplane.controller.pipeline;

import com.hub.controlplane.service.auth.InternalScope;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.controlplane.service.auth.SessionCsrfService;
import com.hub.controlplane.service.pipeline.PipelineTransferService;
import com.hub.core.dto.pipeline.PipelineAppendRequest;
import com.hub.core.dto.pipeline.PipelineCompleteRequest;
import com.hub.core.dto.pipeline.PipelineLeaseRequest;
import com.hub.core.dto.pipeline.PipelinePluginValidationRequest;
import com.hub.core.dto.pipeline.PipelineSubmitRequest;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.pipeline.PipelineInputVO;
import com.hub.core.vo.registry.PluginVO;
import com.hub.core.vo.task.TaskRunVO;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 服务身份、真实用户及当前随机租约分别保护的流水线数据协议，网关不暴露此入口。 */
@RestController
@Hidden
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/internal/v1/projects/{projectId}")
public class InternalPipelineController {

    /** 受控服务身份与调用方范围。 */
    private final InternalServiceGuard guard;

    /** 用户提交的真实会话防伪。 */
    private final SessionCsrfService csrf;

    /** 本服务拥有的版本与预算事务。 */
    private final PipelineTransferService service;

    /**
     * 通过受保护协议执行submit。
     *
     * @param caller 调用方服务标识。
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param body 经过约束校验的请求。
     * @param request 原始用户会话与 CSRF。
     * @return 真实校验或执行结果。
     */
    @PostMapping("/pipeline-submissions")
    public TaskRunVO submit(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @Valid @RequestBody PipelineSubmitRequest body,
            HttpServletRequest request) {
        guard.require(InternalScope.PIPELINE_PROTOCOL, caller, token);
        csrf.verify(request);

        return service.submit(projectId, body);
    }

    /**
     * 通过受保护协议执行validate。
     *
     * @param caller 调用方服务标识。
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param reference 本项目资源标识。
     * @param body 经过约束校验的请求。
     * @param request 原始用户会话与 CSRF。
     * @return 真实校验或执行结果。
     */
    @PostMapping("/pipeline-plugin-validations/{reference}")
    public PluginVO validate(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String reference,
            @Valid @RequestBody PipelinePluginValidationRequest body,
            HttpServletRequest request) {
        guard.require(InternalScope.PIPELINE_PROTOCOL, caller, token);
        csrf.verify(request);

        return service.validate(projectId, reference, body.getParameters());
    }

    /**
     * 通过受保护协议执行preview；控制面服务层仍校验原始用户会话与项目权限。
     *
     * @param caller 调用方服务标识。
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目资源标识。
     * @param versionId 本项目资源标识。
     * @return 真实校验或执行结果。
     */
    @GetMapping("/pipeline-inputs/{datasetId}/{versionId}/preview")
    public List<DatasetSampleVO> preview(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId) {
        guard.require(InternalScope.PIPELINE_PROTOCOL, caller, token);
        return service.preview(projectId, datasetId, versionId);
    }

    /**
     * 通过受保护协议执行input。
     *
     * @param caller 调用方服务标识。
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param taskId 本项目资源标识。
     * @param body 经过约束校验的请求。
     * @return 真实校验或执行结果。
     */
    @PostMapping("/pipeline-tasks/{taskId}/input")
    public PipelineInputVO input(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @Valid @RequestBody PipelineLeaseRequest body) {
        guard.require(InternalScope.PIPELINE_PROTOCOL, caller, token);
        return service.input(projectId, taskId, body.getLeaseToken());
    }

    /**
     * 通过受保护协议执行plugin。
     *
     * @param caller 调用方服务标识。
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param taskId 本项目资源标识。
     * @param reference 本项目资源标识。
     * @param leaseToken 当前代次随机租约。
     * @return 真实校验或执行结果。
     */
    @GetMapping("/pipeline-tasks/{taskId}/plugins/{reference}")
    public PluginVO plugin(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @PathVariable String reference,
            @RequestHeader("X-Hub-Lease") String leaseToken) {
        guard.require(InternalScope.PIPELINE_PROTOCOL, caller, token);
        return service.plugin(projectId, taskId, reference, leaseToken);
    }

    /**
     * 通过受保护协议执行append。
     *
     * @param caller 调用方服务标识。
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param taskId 本项目资源标识。
     * @param body 经过约束校验的请求。
     * @return 真实校验或执行结果。
     */
    @PostMapping("/pipeline-tasks/{taskId}/shards")
    public TaskRunVO append(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @Valid @RequestBody PipelineAppendRequest body) {
        guard.require(InternalScope.PIPELINE_PROTOCOL, caller, token);
        return service.append(projectId, taskId, body);
    }

    /**
     * 通过受保护协议执行complete。
     *
     * @param caller 调用方服务标识。
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param taskId 本项目资源标识。
     * @param body 经过约束校验的请求。
     * @return 真实校验或执行结果。
     */
    @PostMapping("/pipeline-tasks/{taskId}/complete")
    public TaskRunVO complete(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @Valid @RequestBody PipelineCompleteRequest body) {
        guard.require(InternalScope.PIPELINE_PROTOCOL, caller, token);
        return service.complete(projectId, taskId, body);
    }

    /**
     * 通过受保护协议执行status。
     *
     * @param caller 调用方服务标识。
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param taskId 本项目资源标识。
     * @param leaseToken 当前代次随机租约。
     * @return 真实校验或执行结果。
     */
    @GetMapping("/pipeline-tasks/{taskId}/status")
    public TaskRunVO status(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @RequestHeader("X-Hub-Lease") String leaseToken) {
        guard.require(InternalScope.PIPELINE_PROTOCOL, caller, token);
        return service.status(projectId, taskId, leaseToken);
    }

    /**
     * 查询完整固定输入，服务层仍要求原始真实用户会话和项目权限。
     *
     * @param caller 调用方服务标识。
     * @param token 服务身份。
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 固定发布版本。
     * @return 授权元数据。
     */
    @GetMapping("/pipeline-inputs/{datasetId}/{versionId}")
    public PipelineInputVO descriptor(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId) {
        guard.require(InternalScope.PIPELINE_PROTOCOL, caller, token);
        return service.descriptor(projectId, datasetId, versionId);
    }

    /**
     * 核对已绑定的真实任务终态，不需要持久化旧浏览器会话或随机租约。
     *
     * @param caller 调用方服务标识。
     * @param token 服务身份。
     * @param projectId 项目。
     * @param taskId 任务。
     * @param runId 本服务拥有的固定运行。
     * @return 真实任务观测。
     */
    @GetMapping("/pipeline-tasks/{taskId}/state")
    public TaskRunVO state(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @RequestParam String runId) {
        guard.require(InternalScope.PIPELINE_PROTOCOL, caller, token);
        return service.state(projectId, taskId, runId);
    }
}
