package com.hub.controlplane.controller.auth;

import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.auth.InternalScope;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.controlplane.service.auth.SessionCsrfService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.project.QuotaReservationAdmission;
import com.hub.controlplane.service.project.QuotaService;
import com.hub.core.dto.auth.AuthorizationRequest;
import com.hub.core.dto.project.QuotaReservationRequest;
import com.hub.core.dto.project.QuotaSettlementRequest;
import com.hub.core.vo.auth.SessionVO;
import com.hub.core.vo.project.QuotaReservationVO;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 不经网关暴露的授权和预占入口；同时要求真实用户会话与按调用方校验的服务凭证。 */
@RestController
@Hidden
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/internal/v1")
public class InternalAuthorizationController {

    /** 受信服务身份检查。 */
    private final InternalServiceGuard guard;

    /** 会话 CSRF 检查。 */
    private final SessionCsrfService csrf;

    /** 真实账号服务。 */
    private final AccountService accounts;

    /** 项目权限检查。 */
    private final ProjectAccessService access;

    /** 事务性资源预占。 */
    private final QuotaService quotas;

    /** 仅预占入口在开启事务前排队，结算不受此队列影响。 */
    private final QuotaReservationAdmission admission;

    /**
     * 业务服务验证原始用户会话和项目权限，不接受外部主体或角色字段。
     *
     * @param caller 调用方服务标识。
     * @param token 调用方服务密钥。
     * @param body 项目和所需权限。
     * @param request 透传原会话及 CSRF 的内部请求。
     * @return 经过验证的主体视图。
     */
    @PostMapping("/authorize")
    public SessionVO authorize(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @Valid @RequestBody AuthorizationRequest body,
            HttpServletRequest request) {
        guard.require(InternalScope.AUTHORIZATION, caller, token);

        if (body.isWrite()) {
            csrf.verify(request);
        }
        access.require(body.getProjectId(), body.getPermission());

        return accounts.view(accounts.current());
    }

    /**
     * 任务提交前先占用项目容量，超限返回真实 429。
     *
     * @param caller 调用方服务标识。
     * @param token 调用方服务密钥。
     * @param projectId 项目标识。
     * @param body 资源预算。
     * @param request 原始会话和 CSRF。
     * @return 幂等预占结果。
     */
    @PostMapping("/projects/{projectId}/quota-reservations")
    public QuotaReservationVO reserve(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @Valid @RequestBody QuotaReservationRequest body,
            HttpServletRequest request) {
        guard.require(InternalScope.QUOTA, caller, token);
        csrf.verify(request);

        return admission.reserve(projectId, body);
    }

    /**
     * 完成、失败或取消后结算实际用量并释放剩余容量。
     *
     * @param caller 调用方服务标识。
     * @param token 调用方服务密钥。
     * @param projectId 项目标识。
     * @param reservationId 预占标识。
     * @param body 实际用量。
     * @param request 原始会话和 CSRF。
     * @return 幂等结算结果。
     */
    @PostMapping("/projects/{projectId}/quota-reservations/{reservationId}/settle")
    public QuotaReservationVO settle(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String reservationId,
            @Valid @RequestBody QuotaSettlementRequest body,
            HttpServletRequest request) {
        guard.require(InternalScope.QUOTA, caller, token);
        csrf.verify(request);

        return quotas.settle(projectId, reservationId, body);
    }
}
