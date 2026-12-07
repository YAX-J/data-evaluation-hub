package com.hub.clients.controlplane;

import com.hub.core.dto.auth.AuthorizationRequest;
import com.hub.core.dto.project.QuotaReservationRequest;
import com.hub.core.dto.project.QuotaSettlementRequest;
import com.hub.core.dto.task.TaskClaimRequest;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.enums.Permission;
import com.hub.core.vo.auth.SessionVO;
import com.hub.core.vo.credential.CredentialVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.project.QuotaReservationVO;
import com.hub.core.vo.registry.PluginVO;
import com.hub.core.vo.system.ServiceHealthVO;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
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
}
