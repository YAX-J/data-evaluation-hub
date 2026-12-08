package com.hub.pipeline.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.dto.auth.AuthorizationRequest;
import com.hub.core.enums.Permission;
import com.hub.core.vo.auth.SessionVO;
import com.hub.infra.security.AuthorizationProperties;
import com.hub.infra.security.ProjectAuthorizationFilter;
import feign.FeignException;
import feign.Request;
import feign.Response;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 验证直连服务也必须进行会话及项目授权，失败时不进入业务链。 */
class ProjectAuthorizationFilterTest {

    /** 真实控制面客户端代理的测试替身。 */
    private final ControlPlaneClient control = mock(ControlPlaneClient.class);

    /** 模拟客户端可选装配。 */
    @SuppressWarnings("unchecked")
    private final ObjectProvider<ControlPlaneClient> provider = mock(ObjectProvider.class);

    /** 受控内部配置。 */
    private final AuthorizationProperties properties = new AuthorizationProperties();

    /** 实际过滤器。 */
    private ProjectAuthorizationFilter filter;

    /** 初始化受信服务配置。 */
    @BeforeEach
    void setup() {
        properties.setServiceId("hub-pipeline");
        properties.setInternalToken("test-service-token-with-at-least-32-characters");
        when(provider.getIfAvailable()).thenReturn(control);
        filter = new ProjectAuthorizationFilter(properties, provider, new ObjectMapper(),
                new PipelineProjectPermissionResolver());
    }

    /**
     * 外部用户及角色头不能替代有效会话。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void refusesSpoofedHeadersWithoutSession() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/projects/p/pipelines");
        request.addHeader("X-User-Id", "admin");
        request.addHeader("X-Roles", "PROJECT_ADMIN");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(401, response.getStatus());
        verifyNoInteractions(control, chain);
    }

    /**
     * 控制面拒绝或不可用时失败关闭，绝不因网络故障放行。
     *
     * @param status 控制面状态码。
     * @throws Exception 过滤器失败。
     */
    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 503})
    void propagatesSafeAuthorizationFailure(int status) throws Exception {
        var request = request("POST", "/api/v1/projects/p/pipelines");
        var upstream =
                Request.create(
                        Request.HttpMethod.POST,
                        "http://control/internal/v1/authorize",
                        Map.of(),
                        (byte[]) null,
                        StandardCharsets.UTF_8,
                        null);
        var failure =
                FeignException.errorStatus(
                        "authorize",
                        Response.builder()
                                .status(status)
                                .reason("Denied")
                                .request(upstream)
                                .headers(Map.of())
                                .build());
        when(control.authorize(anyString(), anyString(), anyString(), any())).thenThrow(failure);
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(status, response.getStatus());
        verifyNoInteractions(chain);
        assertFalse(response.getContentAsString().contains(properties.getInternalToken()));
    }

    /**
     * 只使用控制面验证结果构建主体上下文，写请求传递正确业务权限与 CSRF。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void forwardsSessionAndChecksDomainPermission() throws Exception {
        var request = request("POST", "/api/v1/projects/p/pipelines/arena/runs");
        request.addHeader("X-User-Id", "forged");
        when(control.authorize(anyString(), anyString(), anyString(), any()))
                .thenReturn(new SessionVO("verified", "成员", "member@example.test", List.of()));
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals("verified", request.getAttribute("hub.subject"));
        assertEquals("p", request.getAttribute("hub.authorizedProject"));
        assertEquals(Permission.PIPELINE_WRITE, request.getAttribute("hub.authorizedPermission"));
        var argument = ArgumentCaptor.forClass(AuthorizationRequest.class);
        verify(control)
                .authorize(
                        eq(properties.getInternalToken()),
                        eq("HUB_SESSION=opaque"),
                        eq("csrf"),
                        argument.capture());
        assertEquals("p", argument.getValue().getProjectId());
        assertEquals(Permission.PIPELINE_WRITE, argument.getValue().getPermission());
        assertTrue(argument.getValue().isWrite());
        verify(chain).doFilter(request, response);
    }

    /**
     * 只读请求使用项目读取权限，不传递写标记。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void usesProjectReadForReadOnlyRequests() throws Exception {
        var request = request("GET", "/api/v1/projects/p/pipelines");
        when(control.authorize(anyString(), anyString(), anyString(), any()))
                .thenReturn(new SessionVO("verified", "成员", "member@example.test", List.of()));
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        var argument = ArgumentCaptor.forClass(AuthorizationRequest.class);
        verify(control)
                .authorize(
                        eq(properties.getInternalToken()),
                        eq("HUB_SESSION=opaque"),
                        eq("csrf"),
                        argument.capture());
        assertEquals(Permission.PROJECT_READ, argument.getValue().getPermission());
        assertFalse(argument.getValue().isWrite());
        verify(chain).doFilter(request, response);
    }

    /**
     * 缺少受控服务密钥不能降级为仅信任 Cookie。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void refusesUnconfiguredServiceIdentity() throws Exception {
        properties.setInternalToken(null);
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request("GET", "/api/v1/projects/p/pipelines"), response, chain);
        assertEquals(503, response.getStatus());
        verifyNoInteractions(control, chain);
    }

    /**
     * 缺少调用方标识时同样失败关闭，不能只凭密钥调用控制面。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void refusesUnconfiguredCallerIdentity() throws Exception {
        properties.setServiceId(" ");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request("GET", "/api/v1/projects/p/pipelines"), response, chain);
        assertEquals(503, response.getStatus());
        verifyNoInteractions(control, chain);
    }

    /**
     * 构造包含原始 Cookie 与 CSRF 的项目请求。
     *
     * @param method 请求方法。
     * @param path 项目路径。
     * @return 请求。
     */
    private MockHttpServletRequest request(String method, String path) {
        var request = new MockHttpServletRequest(method, path);
        request.setCookies(new Cookie("HUB_SESSION", "opaque"));
        request.addHeader("Cookie", "HUB_SESSION=opaque");
        request.addHeader("X-XSRF-TOKEN", "csrf");

        return request;
    }
}
