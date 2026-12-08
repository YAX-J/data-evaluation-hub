package com.hub.eval.controller.gate;

import com.hub.core.vo.gate.GateWebhookVO;
import com.hub.eval.gate.GateWebhookService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** 支持已绑定项目和策略的非交互式 CI 请求。 */
@Profile("middleware")
@RestController
@RequiredArgsConstructor
public class GateWebhookController {

    /** 身份验证及门禁处理。 */
    private final GateWebhookService gates;

    /**
     * 接收原始 CI 命令，以请求认证代替浏览器会话。
     *
     * @param projectId 项目。
     * @param policyId 策略。
     * @param provider 配置的 CI 类型。
     * @param bindingId 部署绑定。
     * @param request 原始 HTTP 请求。
     * @return 判定审计与写回结果。
     */
    @PostMapping("/api/v1/projects/{projectId}/gates/{policyId}/webhooks/{provider:gitlab|jenkins}/{bindingId}")
    public GateWebhookVO accept(
            @PathVariable String projectId, @PathVariable String policyId, @PathVariable String provider,
            @PathVariable String bindingId, HttpServletRequest request) {
        return gates.accept(projectId, policyId, provider, bindingId, request);
    }
}
