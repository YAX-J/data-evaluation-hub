package com.hub.controlplane.controller.dataset;

import com.hub.controlplane.converter.task.TaskConverter;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.InternalScope;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.controlplane.service.auth.SessionCsrfService;
import com.hub.controlplane.service.dataset.DatasetGovernanceService;
import com.hub.controlplane.service.dataset.EvaluationFeedbackService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.dto.report.EvalFeedbackTransfer;
import com.hub.core.dto.report.FeedbackLookupRequest;
import com.hub.core.dto.report.EvalSourceSamplesRequest;
import com.hub.core.dto.report.ReportTaskScopeRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.report.FeedbackProgressVO;
import com.hub.core.vo.eval.EvalChildObservation;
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
import org.springframework.web.bind.annotation.RestController;

/** 服务令牌和真实用户会话共同保护评测分析读取与难例回流。 */
@Hidden
@Profile("middleware")
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/v1/projects/{projectId}/evaluation-reporting")
public class InternalEvaluationFeedbackController {

    /** 内部服务身份与调用方范围。 */
    private final InternalServiceGuard guard;

    /** 真实会话写操作保护。 */
    private final SessionCsrfService csrf;

    /** 数据治理与回流。 */
    private final EvaluationFeedbackService feedback;

    /** 项目授权。 */
    private final ProjectAccessService access;

    /** 判定前重验冻结的发布版本。 */
    private final DatasetGovernanceService governance;

    /** 控制面任务目录。 */
    private final TaskMapper tasks;

    /**
     * 读取报告中对应的已发布输入样本。
     *
     * @param projectId 项目。
     * @param caller 调用方服务标识。
     * @param token 服务凭证。
     * @param request 固定评测来源与样本。
     * @return 真实源数据投影。
     */
    @PostMapping("/samples")
    public List<DatasetSampleVO> samples(
            @PathVariable String projectId,
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @Valid @RequestBody EvalSourceSamplesRequest request) {
        guard.require(InternalScope.EVALUATION_REPORTING, caller, token);
        return feedback.sourceSamples(projectId, request);
    }

    /**
     * 按源评测和有界样本列表查询控制面最新回流状态。
     *
     * @param projectId 当前项目。
     * @param caller 内部服务标识。
     * @param token 服务凭证。
     * @param request 来源和历史收据。
     * @return 同项目的实际导入状态。
     */
    @PostMapping("/feedback-progress")
    public List<FeedbackProgressVO> progress(
            @PathVariable String projectId,
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @Valid @RequestBody FeedbackLookupRequest request) {
        guard.require(InternalScope.EVALUATION_REPORTING, caller, token);
        return feedback.progress(projectId, request);
    }

    /**
     * 批量获取确实完成的推理子任务。
     *
     * @param projectId 项目。
     * @param caller 调用方服务标识。
     * @param token 服务凭证。
     * @param request 来自评测服务的任务范围。
     * @return 已成功的同项目任务。
     */
    @PostMapping("/completed-tasks")
    public List<String> completed(
            @PathVariable String projectId,
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @Valid @RequestBody ReportTaskScopeRequest request) {
        guard.require(InternalScope.EVALUATION_REPORTING, caller, token);
        access.require(projectId, Permission.PROJECT_READ);
        return tasks.completedInferenceIds(projectId, request.getTaskIds());
    }

    /**
     * 为已授权的项目评测读取一批真实子任务状态。
     *
     * @param projectId 项目。
     * @param caller 评测服务标识。
     * @param token 评测服务凭证。
     * @param request 有界任务 ID 集合。
     * @return 不含租约和输入载荷的子任务状态。
     */
    @PostMapping("/task-states")
    public List<TaskRunVO> states(
            @PathVariable String projectId,
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @Valid @RequestBody ReportTaskScopeRequest request) {
        guard.require(InternalScope.EVALUATION_REPORTING, caller, token);
        access.require(projectId, Permission.PROJECT_READ);
        return tasks.inferenceStates(projectId, request.getTaskIds()).stream()
                .map(entity -> TaskConverter.row(entity).getView())
                .toList();
    }

    /**
     * 为评测恢复协调器返回已接收的子任务，覆盖发送成功但关联未写回的情况。
     *
     * @param projectId 固定项目范围。
     * @param caller 调用方标识。
     * @param token 评测服务凭证。
     * @param request 待核对的父运行标识。
     * @return 能够绑定原提交者和请求键的最小状态投影。
     */
    @PostMapping("/reconcile")
    public List<EvalChildObservation> reconcile(
            @PathVariable String projectId,
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @Valid @RequestBody ReportTaskScopeRequest request) {
        guard.require(InternalScope.EVALUATION_REPORTING, caller, token);
        return tasks.evaluationChildren(projectId, request.getTaskIds());
    }

    /**
     * 提供门禁校验使用的实际推理状态和最终样本计数。
     *
     * @param projectId 已授权评测关联的项目。
     * @param taskId 固定推理子任务。
     * @param caller 调用方服务标识。
     * @param token 评测服务内部凭证。
     * @return 不含执行载荷或租约的任务观测。
     */
    @GetMapping("/gate-evidence/{taskId}")
    public TaskRunVO gateEvidence(
            @PathVariable String projectId,
            @PathVariable String taskId,
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token) {
        guard.require(InternalScope.EVALUATION_REPORTING, caller, token);
        var task = TaskConverter.row(tasks.find(projectId, taskId, false))
                .filter(row -> row.getView().getType() == TaskType.EVALUATION)
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "同项目评测子任务不存在"));
        governance.verifyGateDataset(projectId, task);
        return task.getView();
    }

    /**
     * 回流已选难例并建立真实导入任务及血缘。
     *
     * @param projectId 项目。
     * @param caller 调用方服务标识。
     * @param token 服务凭证。
     * @param key 幂等键。
     * @param request 评测来源与目标。
     * @param http 真实用户会话。
     * @return 版本草稿。
     */
    @PostMapping("/feedback")
    public DatasetVersionVO feedback(
            @PathVariable String projectId,
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody EvalFeedbackTransfer request,
            HttpServletRequest http) {
        guard.require(InternalScope.EVALUATION_REPORTING, caller, token);
        csrf.verify(http);
        return feedback.feedback(projectId, key, request);
    }
}
