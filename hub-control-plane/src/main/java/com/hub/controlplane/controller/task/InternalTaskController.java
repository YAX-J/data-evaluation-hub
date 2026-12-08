package com.hub.controlplane.controller.task;

import com.hub.controlplane.service.auth.InternalScope;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.controlplane.service.task.TaskService;
import com.hub.core.dto.task.TaskClaimRequest;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 服务凭证与随机租约双重约束的异步 Worker 协议，不依赖浏览器会话。 */
@RestController
@Profile("middleware")
@Hidden
@RequiredArgsConstructor
public class InternalTaskController {

    /** 受控服务身份与调用方范围校验。 */
    private final InternalServiceGuard guard;

    /** 持久化状态机。 */
    private final TaskService tasks;

    /**
     * 领取远程执行服务拥有的任务；本地导入不通过远程领取。
     *
     * @param caller 调用方服务标识。
     * @param token 调用方服务密钥。
     * @param request Worker 能力。
     * @return 租约或 null。
     */
    @PostMapping("/internal/v1/tasks/claim")
    public TaskLeaseVO claim(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @Valid @RequestBody TaskClaimRequest request) {
        var worker = guard.require(InternalScope.TASK_WORKER, caller, token);
        return tasks.claim(worker, request);
    }

    /**
     * 上报心跳、断点或结束结果，任务租约失效则拒绝。
     *
     * @param caller 调用方服务标识。
     * @param token 调用方服务密钥。
     * @param projectId 项目。
     * @param id 任务。
     * @param request 当前代次累计观测。
     * @return 实际持久化状态。
     */
    @PostMapping("/internal/v1/projects/{projectId}/tasks/{id}/observations")
    public TaskRunVO update(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String id,
            @Valid @RequestBody TaskUpdateRequest request) {
        var worker = guard.require(InternalScope.TASK_WORKER, caller, token);
        return tasks.update(worker, projectId, id, request);
    }
}
