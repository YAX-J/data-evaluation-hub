package com.hub.clients.controlplane;

import com.hub.core.bo.eval.TaskTemplateSnapshot;
import com.hub.core.dto.auth.AuthorizationRequest;
import com.hub.core.dto.pipeline.PipelineAppendRequest;
import com.hub.core.dto.pipeline.PipelineCompleteRequest;
import com.hub.core.dto.pipeline.PipelineLeaseRequest;
import com.hub.core.dto.pipeline.PipelinePluginValidationRequest;
import com.hub.core.dto.pipeline.PipelineSubmitRequest;
import com.hub.core.dto.project.QuotaReservationRequest;
import com.hub.core.dto.project.QuotaSettlementRequest;
import com.hub.core.dto.sut.InferenceSubmission;
import com.hub.core.dto.report.EvalFeedbackTransfer;
import com.hub.core.dto.report.FeedbackLookupRequest;
import com.hub.core.dto.report.EvalSourceSamplesRequest;
import com.hub.core.dto.report.ReportTaskScopeRequest;
import com.hub.core.dto.task.TaskClaimRequest;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.enums.Permission;
import com.hub.core.vo.auth.SessionVO;
import com.hub.core.vo.credential.CredentialVO;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.report.FeedbackProgressVO;
import com.hub.core.vo.eval.EvalChildObservation;
import com.hub.core.vo.pipeline.PipelineInputVO;
import com.hub.core.vo.project.QuotaReservationVO;
import com.hub.core.vo.registry.PluginVO;
import com.hub.core.vo.system.ServiceHealthVO;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
import java.util.List;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

/** 控制面内部客户端；按服务名发现实例，也可通过配置指定直连地址。 */
@FeignClient(
        name = "hub-control-plane",
        contextId = "hubControlPlaneClient",
        url = "${hub.services.control-plane-url:}")
public interface ControlPlaneClient {

    /**
     * 根据真实会话读取报告关联的固定输入。
     *
     * @param token 服务凭证。
     * @param cookie 用户会话。
     * @param projectId 项目。
     * @param request 固定来源和样本。
     * @return 实际样本。
     */
    @PostMapping("/internal/v1/projects/{projectId}/evaluation-reporting/samples")
    List<DatasetSampleVO> reportSamples(@RequestHeader("X-Hub-Service-Token") String token,
            @RequestHeader("Cookie") String cookie, @PathVariable String projectId,
            @RequestBody EvalSourceSamplesRequest request);

    /**
     * 批量读取当前页难例的导入与发布状态。
     *
     * @param token 服务凭证。
     * @param cookie 用户会话。
     * @param projectId 项目标识。
     * @param request 源任务与样本范围。
     * @return 同项目最新回流状态。
     */
    @PostMapping("/internal/v1/projects/{projectId}/evaluation-reporting/feedback-progress")
    List<FeedbackProgressVO> feedbackProgress(
            @RequestHeader("X-Hub-Service-Token") String token,
            @RequestHeader("Cookie") String cookie, @PathVariable String projectId,
            @RequestBody FeedbackLookupRequest request);

    /**
     * 核实指定子任务的真实完成状态。
     *
     * @param token 服务凭证。
     * @param cookie 用户会话。
     * @param projectId 项目。
     * @param request 子任务范围。
     * @return 完成的子任务标识。
     */
    @PostMapping("/internal/v1/projects/{projectId}/evaluation-reporting/completed-tasks")
    List<String> completedReportTasks(@RequestHeader("X-Hub-Service-Token") String token,
            @RequestHeader("Cookie") String cookie, @PathVariable String projectId,
            @RequestBody ReportTaskScopeRequest request);

    /**
     * 通过同一项目会话读取一批评测推理状态。
     *
     * @param token 受控评测服务凭证。
     * @param cookie 用户原会话。
     * @param projectId 项目。
     * @param request 推理任务标识。
     * @return 同项目已存在的推理任务状态。
     */
    @PostMapping("/internal/v1/projects/{projectId}/evaluation-reporting/task-states")
    List<TaskRunVO> inferenceStates(
            @RequestHeader("X-Hub-Service-Token") String token,
            @RequestHeader("Cookie") String cookie,
            @PathVariable String projectId,
            @RequestBody ReportTaskScopeRequest request);

    /**
     * 核对父评测已发出的请求，供重启恢复与报告状态索引使用。
     *
     * @param token 评测服务令牌。
     * @param projectId 固定项目。
     * @param request 父运行标识。
     * @return 控制面已接收的最小子任务观测。
     */
    @PostMapping("/internal/v1/projects/{projectId}/evaluation-reporting/reconcile")
    List<EvalChildObservation> evaluationChildren(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @RequestBody ReportTaskScopeRequest request);
    /**
     * 向控制面提交已授权的实际难例回流。
     *
     * @param token 服务凭证。
     * @param cookie 真实会话。
     * @param csrf 防跨站凭证。
     * @param projectId 项目。
     * @param key 幂等键。
     * @param request 可信来源与目标。
     * @return 已持久化版本。
     */
    @PostMapping("/internal/v1/projects/{projectId}/evaluation-reporting/feedback")
    DatasetVersionVO feedbackEvaluation(@RequestHeader("X-Hub-Service-Token") String token,
            @RequestHeader("Cookie") String cookie, @RequestHeader("X-XSRF-TOKEN") String csrf,
            @PathVariable String projectId, @RequestHeader("Idempotency-Key") String key,
            @RequestBody EvalFeedbackTransfer request);

    /**
     * 领取本服务实际支持的异步任务，没有工作时返回 null。
     *
     * @param token 服务密钥。
     * @param request Worker 标识与任务类型。
     * @return 当前代次租约。
     */
    @PostMapping("/internal/v1/tasks/claim")
    TaskLeaseVO claimTask(
            @RequestHeader("X-Hub-Service-Token") String token,
            @RequestBody TaskClaimRequest request);

    /**
     * 查询已授权门禁关联的实际评测子任务状态。
     *
     * @param token 受控内部凭证。
     * @param projectId 项目。
     * @param taskId 固定子任务。
     * @return 真实状态及样本计数。
     */
    @GetMapping("/internal/v1/projects/{projectId}/evaluation-reporting/gate-evidence/{taskId}")
    TaskRunVO gateEvidence(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @PathVariable String taskId);

    /**
     * 用当前租约上报心跳、断点和累计消耗，不转发过期浏览器身份。
     *
     * @param token 服务密钥。
     * @param projectId 项目。
     * @param id 任务。
     * @param request 完整累计观测。
     * @return 真实任务状态。
     */
    @PostMapping("/internal/v1/projects/{projectId}/tasks/{id}/observations")
    TaskRunVO observeTask(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @PathVariable String id,
            @RequestBody TaskUpdateRequest request);

    /**
     * 提交绑定固定模型及数据版本的推理任务。
     *
     * @param token 服务身份。
     * @param projectId 项目。
     * @param cookie 真实用户会话。
     * @param csrf 写操作 CSRF。
     * @param key 幂等键。
     * @param request 提交快照。
     * @return 控制面任务状态。
     */
    @PostMapping("/internal/v1/projects/{projectId}/inference-submissions")
    TaskRunVO submitInference(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @RequestHeader("Cookie") String cookie,
            @RequestHeader("X-XSRF-TOKEN") String csrf,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody InferenceSubmission request);

    /**
     * 按真实用户会话查询同项目的任务状态。
     *
     * @param cookie 用户会话。
     * @param projectId 项目。
     * @param id 任务标识。
     * @return 当前任务。
     */
    @GetMapping("/api/v1/projects/{projectId}/tasks/{id}")
    TaskRunVO taskState(
            @RequestHeader("Cookie") String cookie, @PathVariable String projectId, @PathVariable String id);

    /**
     * 使用用户会话发起真实任务操作。
     *
     * @param cookie 用户会话。
     * @param csrf 防跨站请求值。
     * @param projectId 项目。
     * @param id 任务标识。
     * @param action 任务命令。
     * @return 当前任务。
     */
    @PostMapping("/api/v1/projects/{projectId}/tasks/{id}/{action}")
    TaskRunVO taskCommand(
            @RequestHeader("Cookie") String cookie, @RequestHeader("X-XSRF-TOKEN") String csrf,
            @PathVariable String projectId, @PathVariable String id, @PathVariable String action);

    /**
     * 获取租约绑定的已发布样本。
     *
     * @param token 服务身份。
     * @param projectId 项目。
     * @param taskId 任务。
     * @param lease 当前租约。
     * @param offset 起始位置。
     * @param size 分页大小。
     * @return 有界样本页。
     */
    @GetMapping("/internal/v1/projects/{projectId}/inference-tasks/{taskId}/samples")
    List<DatasetSampleVO> inferenceSamples(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @RequestHeader("X-Hub-Lease") String lease,
            @RequestParam long offset,
            @RequestParam int size);

    /**
     * 验证任务插件的项目权限和运行时契约。
     *
     * @param token 服务凭证。
     * @param cookie 原用户会话。
     * @param projectId 项目。
     * @param id 项目登记引用。
     * @return 可用插件快照。
     */
    @GetMapping("/internal/v1/projects/{projectId}/plugins/{id}/reference")
    PluginVO pluginReference(
            @RequestHeader("X-Hub-Service-Token") String token,
            @RequestHeader("Cookie") String cookie,
            @PathVariable String projectId,
            @PathVariable String id);

    /**
     * 验证任务凭证的项目使用权，不传输明文秘密。
     *
     * @param token 服务凭证。
     * @param cookie 原用户会话。
     * @param projectId 项目。
     * @param id 稳定引用。
     * @return 固定掩码元数据。
     */
    @GetMapping("/internal/v1/projects/{projectId}/credentials/{id}/reference")
    CredentialVO credentialReference(
            @RequestHeader("X-Hub-Service-Token") String token,
            @RequestHeader("Cookie") String cookie,
            @PathVariable String projectId,
            @PathVariable String id);

    /**
     * 查询控制面实例的实际存活状态，不代表其下游业务任务全部可用。
     *
     * @return 远程服务的探活响应，调用失败时向调用方传播异常。
     */
    @GetMapping("/actuator/health")
    ServiceHealthVO health();

    /**
     * 校验受信服务转发的用户会话及项目权限。
     *
     * @param serviceToken 受控服务密钥。
     * @param cookie 原始用户会话 Cookie。
     * @param csrfToken 原始 CSRF 头，写操作必需。
     * @param request 项目及权限声明，不包含用户或角色。
     * @return 已验证真实主体，失败传播原始 HTTP 状态。
     */
    @PostMapping("/internal/v1/authorize")
    SessionVO authorize(
            @RequestHeader("X-Hub-Service-Token") String serviceToken,
            @RequestHeader("Cookie") String cookie,
            @RequestHeader("X-XSRF-TOKEN") String csrfToken,
            @RequestBody AuthorizationRequest request);

    /**
     * 提交真实任务前预占项目配额。
     *
     * @param serviceToken 服务密钥。
     * @param cookie 用户会话。
     * @param csrfToken 用户 CSRF 头。
     * @param projectId 项目标识。
     * @param request 幂等预算。
     * @return 预占结果，超限传播 429。
     */
    @PostMapping("/internal/v1/projects/{projectId}/quota-reservations")
    QuotaReservationVO reserveQuota(
            @RequestHeader("X-Hub-Service-Token") String serviceToken,
            @RequestHeader("Cookie") String cookie,
            @RequestHeader("X-XSRF-TOKEN") String csrfToken,
            @PathVariable String projectId,
            @RequestBody QuotaReservationRequest request);

    /**
     * 真实任务结束后幂等结算。
     *
     * @param serviceToken 服务密钥。
     * @param cookie 用户会话。
     * @param csrfToken 用户 CSRF 头。
     * @param projectId 项目标识。
     * @param reservationId 预占标识。
     * @param request 实际用量。
     * @return 已结算预占。
     */
    @PostMapping("/internal/v1/projects/{projectId}/quota-reservations/{reservationId}/settle")
    QuotaReservationVO settleQuota(
            @RequestHeader("X-Hub-Service-Token") String serviceToken,
            @RequestHeader("Cookie") String cookie,
            @RequestHeader("X-XSRF-TOKEN") String csrfToken,
            @PathVariable String projectId,
            @PathVariable String reservationId,
            @RequestBody QuotaSettlementRequest request);

    /**
     * 套件或门禁绑定前校验已发布版本，禁止 TRAIN 分区进入正式评测。
     *
     * @param token 服务身份。
     * @param cookie 原始用户会话。
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 固定版本。
     * @param permission EVAL_WRITE 或 GATE_WRITE。
     * @return 校验通过的版本快照。
     */
    @GetMapping(
            "/internal/v1/projects/{projectId}/datasets/{datasetId}/versions/{versionId}/evaluation-reference")
    DatasetVersionVO evaluationReference(
            @RequestHeader("X-Hub-Service-Token") String token,
            @RequestHeader("Cookie") String cookie,
            @PathVariable String projectId,
            @PathVariable String datasetId,
            @PathVariable String versionId,
            @RequestParam Permission permission);

    /**
     * 调用控制面受保护流水线submit协议。
     *
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param cookie 原始真实会话。
     * @param csrfToken 原始写请求 CSRF。
     * @param body 有界请求。
     * @return 控制面真实结果。
     */
    @PostMapping("/internal/v1/projects/{projectId}/pipeline-submissions")
    TaskRunVO pipelineSubmit(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @RequestHeader("Cookie") String cookie,
            @RequestHeader("X-XSRF-TOKEN") String csrfToken,
            @RequestBody PipelineSubmitRequest body);

    /**
     * 调用控制面受保护流水线validate协议。
     *
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param cookie 原始真实会话。
     * @param csrfToken 原始写请求 CSRF。
     * @param reference 固定资源标识。
     * @param body 有界请求。
     * @return 控制面真实结果。
     */
    @PostMapping("/internal/v1/projects/{projectId}/pipeline-plugin-validations/{reference}")
    PluginVO pipelineValidate(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @RequestHeader("Cookie") String cookie,
            @RequestHeader("X-XSRF-TOKEN") String csrfToken,
            @PathVariable String reference,
            @RequestBody PipelinePluginValidationRequest body);

    /**
     * 调用控制面受保护流水线preview协议。
     *
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param cookie 原始真实会话。
     * @param datasetId 固定资源标识。
     * @param versionId 固定资源标识。
     * @return 控制面真实结果。
     */
    @GetMapping("/internal/v1/projects/{projectId}/pipeline-inputs/{datasetId}/{versionId}/preview")
    List<DatasetSampleVO> pipelinePreview(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @RequestHeader("Cookie") String cookie,
            @PathVariable String datasetId,
            @PathVariable String versionId);

    /**
     * 调用控制面受保护流水线input协议。
     *
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param taskId 固定资源标识。
     * @param body 有界请求。
     * @return 控制面真实结果。
     */
    @PostMapping("/internal/v1/projects/{projectId}/pipeline-tasks/{taskId}/input")
    PipelineInputVO pipelineInput(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @RequestBody PipelineLeaseRequest body);

    /**
     * 调用控制面受保护流水线plugin协议。
     *
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param taskId 固定资源标识。
     * @param reference 固定资源标识。
     * @param leaseToken 当前领取随机租约。
     * @return 控制面真实结果。
     */
    @GetMapping("/internal/v1/projects/{projectId}/pipeline-tasks/{taskId}/plugins/{reference}")
    PluginVO pipelinePlugin(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @PathVariable String reference,
            @RequestHeader("X-Hub-Lease") String leaseToken);

    /**
     * 调用控制面受保护流水线append协议。
     *
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param taskId 固定资源标识。
     * @param body 有界请求。
     * @return 控制面真实结果。
     */
    @PostMapping("/internal/v1/projects/{projectId}/pipeline-tasks/{taskId}/shards")
    TaskRunVO pipelineAppend(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @RequestBody PipelineAppendRequest body);

    /**
     * 调用控制面受保护流水线complete协议。
     *
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param taskId 固定资源标识。
     * @param body 有界请求。
     * @return 控制面真实结果。
     */
    @PostMapping("/internal/v1/projects/{projectId}/pipeline-tasks/{taskId}/complete")
    TaskRunVO pipelineComplete(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @RequestBody PipelineCompleteRequest body);

    /**
     * 调用控制面受保护流水线status协议。
     *
     * @param token 服务凭证。
     * @param projectId 项目隔离标识。
     * @param taskId 固定资源标识。
     * @param leaseToken 当前领取随机租约。
     * @return 控制面真实结果。
     */
    @GetMapping("/internal/v1/projects/{projectId}/pipeline-tasks/{taskId}/status")
    TaskRunVO pipelineStatus(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @RequestHeader("X-Hub-Lease") String leaseToken);

    /**
     * 校验流水线的完整固定输入元数据。
     *
     * @param token 服务身份。
     * @param projectId 项目。
     * @param cookie 原始真实用户会话。
     * @param datasetId 输入数据集。
     * @param versionId 固定发布版本。
     * @return 已授权的输入目录。
     */
    @GetMapping("/internal/v1/projects/{projectId}/pipeline-inputs/{datasetId}/{versionId}")
    PipelineInputVO pipelineDescriptor(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @RequestHeader("Cookie") String cookie,
            @PathVariable String datasetId,
            @PathVariable String versionId);

    /**
     * 补偿核对本服务已持久化运行的真实控制面终态，不返回样本或任务载荷。
     *
     * @param token 服务身份。
     * @param projectId 项目。
     * @param taskId 真实任务。
     * @param runId 固定加工运行绑定。
     * @return 当前真实任务状态。
     */
    @GetMapping("/internal/v1/projects/{projectId}/pipeline-tasks/{taskId}/state")
    TaskRunVO pipelineState(
            @RequestHeader("X-Hub-Service-Token") String token,
            @PathVariable String projectId,
            @PathVariable String taskId,
            @RequestParam String runId);

    /**
     * 校验评测服务身份和真实用户权限后读取已发布模板。
     *
     * @param token 内部凭证。
     * @param cookie 会话。
     * @param projectId 项目。
     * @param id 模板。
     * @param version 版本。
     * @return 固定快照。
     */
    @GetMapping("/internal/v1/projects/{projectId}/task-templates/{id}/{version}")
    TaskTemplateSnapshot taskTemplate(@RequestHeader("X-Hub-Service-Token") String token,
            @RequestHeader("Cookie") String cookie, @PathVariable String projectId, @PathVariable String id,
            @PathVariable String version);
}
