package com.hub.eval.controller.sut;

import com.hub.core.dto.sut.AgentSandboxPlanRequest;
import com.hub.core.dto.sut.InferenceRunRequest;
import com.hub.core.dto.sut.SutRegistrationRequest;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.sut.AgentSandboxPlanVO;
import com.hub.core.vo.sut.SutConnectionVO;
import com.hub.core.vo.sut.SutRegistrationVO;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.eval.service.sut.SutRegistryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 项目 SUT 登记和推理任务入口。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}")
public class SutController {

    /** 登记与提交服务。 */
    private final SutRegistryService service;

    /**
     * 读取项目登记目录。
     *
     * @param projectId 项目。
     * @param page 页码。
     * @param pageSize 页大小。
     * @param query 搜索文本。
     * @param request 已鉴权请求。
     * @return 结果页。
     */
    @GetMapping("/suts")
    public PageVO<SutRegistrationVO> list(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(200) int pageSize,
            @RequestParam(defaultValue = "") @Size(max = 200) String query,
            HttpServletRequest request) {
        return service.list(projectId, page, pageSize, query, request);
    }

    /**
     * 读取一个固定 SUT 版本。
     *
     * @param projectId 项目。
     * @param id 版本登记标识。
     * @param request 已鉴权请求。
     * @return 项目登记。
     */
    @GetMapping("/suts/{id}")
    public SutRegistrationVO get(@PathVariable String projectId, @PathVariable String id, HttpServletRequest request) {
        return service.get(projectId, id, request);
    }

    /**
     * 新增不可原地修改的被测版本。
     *
     * @param projectId 项目。
     * @param body 登记请求。
     * @param request 已鉴权请求。
     * @return 创建结果。
     */
    @PostMapping("/suts")
    @ResponseStatus(HttpStatus.CREATED)
    public SutRegistrationVO register(
            @PathVariable String projectId, @Valid @RequestBody SutRegistrationRequest body, HttpServletRequest request) {
        return service.register(projectId, body, request);
    }

    /**
     * 修改登记可用性。
     *
     * @param projectId 项目。
     * @param id 版本登记标识。
     * @param status 目标状态。
     * @param request 已鉴权请求。
     * @return 变更后的登记。
     */
    @PostMapping("/suts/{id}/status")
    public SutRegistrationVO status(
            @PathVariable String projectId, @PathVariable String id, @RequestParam ManagedStatus status,
            HttpServletRequest request) {
        return service.status(projectId, id, status, request);
    }

    /**
     * 探测已登记服务的实际连通性。
     *
     * @param projectId 项目。
     * @param id 版本登记标识。
     * @param request 已鉴权请求。
     * @return 连接检测结果。
     */
    @PostMapping("/suts/{id}/test")
    public SutConnectionVO probe(@PathVariable String projectId, @PathVariable String id, HttpServletRequest request) {
        return service.probe(projectId, id, request);
    }

    /**
     * 校验并生成开源 Agent 隔离沙箱运行清单与 agent-trace 被测登记预设。
     *
     * @param projectId 项目标识。
     * @param body 沙箱规划请求。
     * @param request 已鉴权请求。
     * @return 清单、启动命令与登记预设。
     */
    @PostMapping("/suts/agent-sandbox/plan")
    public AgentSandboxPlanVO planAgentSandbox(
            @PathVariable String projectId,
            @Valid @RequestBody AgentSandboxPlanRequest body,
            HttpServletRequest request) {
        return service.planAgentSandbox(projectId, body, request);
    }

    /**
     * 提交全量推理或分层快速预检。
     *
     * @param projectId 项目。
     * @param key 幂等键。
     * @param body 运行参数。
     * @param request 已鉴权请求。
     * @return 持久化调度回执。
     */
    @PostMapping("/evaluations/inference")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public TaskRunVO start(
            @PathVariable String projectId, @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody InferenceRunRequest body, HttpServletRequest request) {
        return service.submit(projectId, key, body, request);
    }
}
