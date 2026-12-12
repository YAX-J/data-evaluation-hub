package com.hub.eval.gate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.enums.GateStatus;
import com.hub.core.vo.gate.GateAuditVO;
import com.hub.eval.config.EvalProjectPermissionResolver;
import com.hub.eval.controller.gate.GateController;
import com.hub.eval.controller.gate.GateWebhookController;
import com.hub.eval.controller.sut.SutExceptionHandler;
import com.hub.eval.mapper.gate.GateStore;
import com.hub.infra.security.AuthorizationProperties;
import com.hub.infra.security.ProjectAuthorizationFilter;
import jakarta.validation.Validation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 验证 CI 鉴权只接管指定入口，并在拒绝认证时阻止任何门禁或回写。 */
class GateWebhookHttpTest {

    /**
     * 验证错误令牌返回 403、有效令牌到达固定策略及普通写接口仍要求会话。
     *
     * @throws Exception 测试请求分发失败。
     */
    @Test
    void delegatesOnlyExactCiPostToWebhookAuthentication() throws Exception {
        var reader = new ObjectMapper();
        var secret = "fixture-gitlab-webhook-token-12345678";
        var config = new GateWebhookProperties();
        var bound = new GateWebhookProperties.Binding();
        bound.setSecret(secret);
        bound.setProvider("gitlab");
        bound.setProjectId("project");
        bound.setPolicyId("policy");
        config.setBindings(Map.of("binding", bound));
        var gates = mock(GateService.class);
        var store = mock(GateStore.class);
        var comments = mock(GateComments.class);
        var client = mock(ControlPlaneClient.class);
        var beans = new StaticListableBeanFactory(Map.of("control", client));
        var filter = new ProjectAuthorizationFilter(new AuthorizationProperties(),
                beans.getBeanProvider(ControlPlaneClient.class), reader, new EvalProjectPermissionResolver());

        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var accept = new GateWebhookService(config, new GateWebhookVerifier(), gates, store,
                    comments, reader, factory.getValidator());
            var mvc = MockMvcBuilders.standaloneSetup(new GateWebhookController(accept), new GateController(gates))
                    .setControllerAdvice(new SutExceptionHandler()).addFilters(filter).build();
            String endpoint = "/api/v1/projects/project/gates/policy/webhooks/gitlab/binding";
            String fixture = "{\"taskId\":\"task\",\"commitSha\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}";
            mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(fixture)
                            .header("X-Gitlab-Token", "wrong").header("X-Gitlab-Event-UUID", "event"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
            mvc.perform(post("/api/v1/projects/project/gates/policy/evaluate").contentType(MediaType.APPLICATION_JSON)
                            .content(fixture).header("X-Gitlab-Token", secret))
                    .andExpect(status().isUnauthorized());
            verifyNoInteractions(gates, store, comments, client);
            var audit = new GateAuditVO("audit", "policy", "task", "sut", null, GateStatus.PASS,
                    null, List.of(), List.of(), List.of(), null, null, null);
            when(gates.evaluate(eq("project"), eq("policy"), eq("ci:gitlab:binding"), eq("event"), any()))
                    .thenReturn(audit);
            when(comments.markdown("project", audit)).thenReturn("门禁通过");
            mvc.perform(post(endpoint).contentType(MediaType.APPLICATION_JSON).content(fixture)
                            .header("X-Gitlab-Token", secret).header("X-Gitlab-Event-UUID", "event"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.execution.status").value("PASS"))
                    .andExpect(jsonPath("$.published").value(false));
            verify(gates).evaluate(eq("project"), eq("policy"), eq("ci:gitlab:binding"), eq("event"), any());
            verifyNoInteractions(store, client);
        }
    }
}
