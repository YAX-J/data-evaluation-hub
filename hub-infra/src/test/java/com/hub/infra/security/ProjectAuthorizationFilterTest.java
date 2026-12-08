package com.hub.infra.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.auth.SessionVO;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 验证共享项目授权过滤器完整保留会话、CSRF、失败关闭及请求属性语义。 */
class ProjectAuthorizationFilterTest {

    /** 真实控制面客户端代理的测试替身。 */
    private final ControlPlaneClient control = mock(ControlPlaneClient.class);

    /** 模拟客户端可选装配。 */
    @SuppressWarnings("unchecked")
    private final ObjectProvider<ControlPlaneClient> provider = mock(ObjectProvider.class);

    /** 模拟服务侧路径权限策略。 */
    private final ProjectPermissionResolver resolver = mock(ProjectPermissionResolver.class);

    /** 受控内部配置。 */
    private final AuthorizationProperties properties = new AuthorizationProperties();

    /** 实际过滤器。 */
    private ProjectAuthorizationFilter filter;

    /** 初始化受信服务配置与默认权限策略。 */
    @BeforeEach
    void setup() {
        properties.setServiceId("hub-test");
        properties.setInternalToken("test-service-token-with-at-least-32-characters");
        when(provider.getIfAvailable()).thenReturn(control);
        when(resolver.resolve(anyString(), anyString())).thenReturn(Permission.EVAL_WRITE);
        filter = new ProjectAuthorizationFilter(properties, provider, new ObjectMapper(), resolver);
    }

    /**
     * 非 API 请求不触发会话或项目授权。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void passesNonApiRequestWithoutAuthorization() throws Exception {
        var request = new MockHttpServletRequest("GET", "/actuator/health");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(200, response.getStatus());
        verify(chain).doFilter(request, response);
        verifyNoInteractions(control);
    }

    /**
     * API 请求必须携带合法项目路径，否则直接拒绝。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void rejectsApiRequestWithoutValidProject() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/health");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(403, response.getStatus());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertTrue(response.getContentAsString().contains("FORBIDDEN"));
        verifyNoInteractions(control, chain);
    }

    /**
     * 缺失原始会话时不能信任任何外部身份头。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void refusesMissingSession() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/projects/p/evaluations");
        request.addHeader("X-User-Id", "admin");
        request.addHeader("X-Roles", "PROJECT_ADMIN");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("UNAUTHENTICATED"));
        verifyNoInteractions(control, chain);
    }

    /**
     * 空白会话 Cookie 与缺失会话一样拒绝。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void refusesBlankSessionCookie() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/projects/p/evaluations");
        request.setCookies(new Cookie("HUB_SESSION", ""));
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(401, response.getStatus());
        verifyNoInteractions(control, chain);
    }

    /**
     * 未配置服务密钥时失败关闭，不降级为仅信任 Cookie。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void refusesMissingServiceToken() throws Exception {
        properties.setInternalToken(null);
        assertUnavailable();
    }

    /**
     * 服务密钥过短时与未配置一样失败关闭。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void refusesShortServiceToken() throws Exception {
        properties.setInternalToken("short");
        assertUnavailable();
    }

    /**
     * 缺少调用方标识时不能只凭密钥调用控制面。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void refusesBlankCallerIdentity() throws Exception {
        properties.setServiceId(" ");
        assertUnavailable();
    }

    /**
     * 控制面客户端未装配时失败关闭。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void refusesMissingControlPlaneClient() throws Exception {
        when(provider.getIfAvailable()).thenReturn(null);
        assertUnavailable();
    }

    /**
     * 授权响应缺少主体时按服务不可用处理。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void refusesMissingAuthorizedSubject() throws Exception {
        when(control.authorize(anyString(), anyString(), anyString(), any()))
                .thenReturn(null);
        var request = request("GET", "/api/v1/projects/p/evaluations");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(503, response.getStatus());
        assertTrue(response.getContentAsString().contains("SERVICE_UNAVAILABLE"));
        verifyNoInteractions(chain);
    }

    /**
     * 授权响应主体标识为空白时同样失败关闭。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void refusesBlankAuthorizedSubject() throws Exception {
        when(control.authorize(anyString(), anyString(), anyString(), any()))
                .thenReturn(session(" "));
        var request = request("GET", "/api/v1/projects/p/evaluations");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(503, response.getStatus());
        verifyNoInteractions(chain);
    }

    /**
     * 写请求转发原始会话、CSRF 和策略权限，并写入完整授权属性。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void forwardsSessionCsrfAndPermissionOnWrite() throws Exception {
        var request = request("POST", "/api/v1/projects/p/evaluations");
        request.addHeader("X-User-Id", "forged");
        when(control.authorize(anyString(), anyString(), anyString(), any()))
                .thenReturn(session("verified"));
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals("verified", request.getAttribute("hub.subject"));
        assertEquals("p", request.getAttribute("hub.authorizedProject"));
        assertEquals(Permission.EVAL_WRITE, request.getAttribute("hub.authorizedPermission"));
        var argument = ArgumentCaptor.forClass(AuthorizationRequest.class);
        verify(control)
                .authorize(
                        eq(properties.getInternalToken()),
                        eq("HUB_SESSION=opaque"),
                        eq("csrf"),
                        argument.capture());
        assertEquals("p", argument.getValue().getProjectId());
        assertEquals(Permission.EVAL_WRITE, argument.getValue().getPermission());
        assertTrue(argument.getValue().isWrite());
        verify(chain).doFilter(request, response);
    }

    /**
     * 只读请求保留策略返回的读取权限，并且不设置写标记。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void forwardsReadPermissionWithoutWriteFlag() throws Exception {
        when(resolver.resolve(anyString(), anyString())).thenReturn(Permission.PROJECT_READ);
        var request = request("GET", "/api/v1/projects/p/evaluations");
        when(control.authorize(anyString(), anyString(), anyString(), any()))
                .thenReturn(session("verified"));
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(Permission.PROJECT_READ, request.getAttribute("hub.authorizedPermission"));
        var argument = ArgumentCaptor.forClass(AuthorizationRequest.class);
        verify(control)
                .authorize(
                        eq(properties.getInternalToken()),
                        eq("HUB_SESSION=opaque"),
                        eq("csrf"),
                        argument.capture());
        assertFalse(argument.getValue().isWrite());
        verify(chain).doFilter(request, response);
    }

    /**
     * 策略返回 null 时跳过整个用户授权流程，供专用凭证入口使用。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void skipsAuthorizationWhenResolverReturnsNull() throws Exception {
        when(resolver.resolve(anyString(), anyString())).thenReturn(null);
        properties.setInternalToken(null);
        var request = new MockHttpServletRequest(
                "POST", "/api/v1/projects/p/gates/policy/webhooks/gitlab/binding");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(200, response.getStatus());
        verify(chain).doFilter(request, response);
        verifyNoInteractions(control);
    }

    /**
     * 控制面拒绝或不可用时失败关闭，并映射为稳定安全状态码。
     *
     * @param upstreamStatus 控制面返回状态码。
     * @param expectedStatus 过滤器输出状态码。
     * @throws Exception 过滤器失败。
     */
    @ParameterizedTest
    @CsvSource({"401, 401", "403, 403", "404, 404", "429, 429", "500, 503"})
    void mapsControlPlaneFailuresToSafeStatus(int upstreamStatus, int expectedStatus) throws Exception {
        var request = request("POST", "/api/v1/projects/p/evaluations");
        when(control.authorize(anyString(), anyString(), anyString(), any()))
                .thenThrow(failure(upstreamStatus));
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(expectedStatus, response.getStatus());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertFalse(response.getContentAsString().contains(properties.getInternalToken()));
        verifyNoInteractions(chain);
    }

    /**
     * 服务入口复核请求属性，项目和权限任一不匹配都拒绝。
     */
    @Test
    void requireRejectsMismatchedAuthorizedContext() {
        var request = new MockHttpServletRequest();
        request.setAttribute("hub.authorizedProject", "p");
        request.setAttribute("hub.authorizedPermission", Permission.EVAL_WRITE);

        var projectError =
                assertThrows(
                        HubException.class,
                        () -> ProjectAuthorizationFilter.require(request, "other", Permission.EVAL_WRITE));
        assertEquals(ErrorCode.FORBIDDEN, projectError.getErrorCode());
        var permissionError =
                assertThrows(
                        HubException.class,
                        () -> ProjectAuthorizationFilter.require(request, "p", Permission.PROJECT_READ));
        assertEquals(ErrorCode.FORBIDDEN, permissionError.getErrorCode());
        ProjectAuthorizationFilter.require(request, "p", Permission.EVAL_WRITE);
    }

    /**
     * 断言项目授权服务未配置时保持失败关闭。
     *
     * @throws Exception 过滤器失败。
     */
    private void assertUnavailable() throws Exception {
        var request = request("GET", "/api/v1/projects/p/evaluations");
        var response = new MockHttpServletResponse();
        var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertEquals(503, response.getStatus());
        assertTrue(response.getContentAsString().contains("SERVICE_UNAVAILABLE"));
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

    /**
     * 构造控制面返回的已认证主体。
     *
     * @param id 主体标识。
     * @return 会话视图。
     */
    private SessionVO session(String id) {
        return new SessionVO(id, "成员", "member@example.test", List.of());
    }

    /**
     * 构造指定状态码的 Feign 失败响应。
     *
     * @param status 控制面状态码。
     * @return Feign 异常。
     */
    private FeignException failure(int status) {
        var upstream =
                Request.create(
                        Request.HttpMethod.POST,
                        "http://control/internal/v1/authorize",
                        Map.of(),
                        (byte[]) null,
                        StandardCharsets.UTF_8,
                        null);

        return FeignException.errorStatus(
                "authorize",
                Response.builder()
                        .status(status)
                        .reason("Denied")
                        .request(upstream)
                        .headers(Map.of())
                        .build());
    }
}
