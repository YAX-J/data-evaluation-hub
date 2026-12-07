package com.hub.controlplane.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.hub.controlplane.config.GovernanceSecurityConfiguration;
import com.hub.controlplane.controller.auth.AuthController;
import com.hub.controlplane.controller.common.ApiExceptionHandler;
import com.hub.controlplane.converter.auth.UserAccountConverter;
import com.hub.controlplane.entity.auth.UserAccountEntity;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.controlplane.service.auth.LoginThrottleService;
import com.hub.controlplane.service.auth.SessionCsrfService;
import com.hub.controlplane.service.impl.auth.AccountServiceImpl;
import com.hub.core.bo.auth.UserAccount;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** 使用真实安全过滤链与密码校验验证匿名 CSRF、会话轮换、账号失效和安全错误。 */
@WebMvcTest(AuthController.class)
@ActiveProfiles("middleware")
@Import({
    GovernanceSecurityConfiguration.class,
    AccountServiceImpl.class,
    SessionCsrfService.class,
    ApiExceptionHandler.class
})
class AuthenticationHttpTest {

    /** 测试账号密码，仅存在测试源码。 */
    private static final String PASSWORD = "Test-password-2026";

    /** 真实 BCrypt 哈希，覆盖正常密码比对。 */
    private static final String HASH = new BCryptPasswordEncoder(12).encode(PASSWORD);

    /** 实际 MVC 与安全过滤器链。 */
    @Autowired
    private MockMvc mvc;

    /** 仅替换持久化，认证与 CSRF 业务不使用成功桩。 */
    @MockBean
    private UserAccountMapper users;

    /** 当前用例只验证认证协议，分布式限流在真实数据库测试中验证。 */
    @MockBean
    private LoginThrottleService throttle;

    /** 配置一个真实哈希的启用账号。 */
    @BeforeEach
    void account() {
        var user =
                new UserAccount(
                        "u", "developer", "开发者", "dev@example.test", HASH, true, false, true);
        when(users.findByLogin("developer"))
                .thenReturn(Optional.of(UserAccountConverter.entity(user)));
        when(users.findById("u")).thenReturn(Optional.of(UserAccountConverter.entity(user)));
    }

    /**
     * 未登录 GET me 仍初始化令牌，登录缺少令牌时被拒绝。
     *
     * @throws Exception MVC 调用失败。
     */
    @Test
    void anonymousBootstrapAndLoginCsrfAreEnforced() throws Exception {
        var result =
                mvc.perform(get("/api/v1/auth/me"))
                        .andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                        .andReturn();
        assertNotNull(result.getRequest().getSession(false));
        assertTrue(result.getResponse().getHeader("Set-Cookie").contains("XSRF-TOKEN="));
        mvc.perform(
                        post("/api/v1/auth/login")
                                .session((MockHttpSession) result.getRequest().getSession(false))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(login(PASSWORD)))
                .andExpect(status().isForbidden());
    }

    /**
     * 正确密码轮换会话 ID 和 CSRF，旧令牌不能用于写操作。
     *
     * @throws Exception MVC 调用失败。
     */
    @Test
    void loginRotatesSessionAndRejectsOldCsrf() throws Exception {
        var bootstrap = bootstrap();
        var session = (MockHttpSession) bootstrap.getRequest().getSession(false);
        String oldId = session.getId();
        String oldToken = token(bootstrap);
        var login =
                mvc.perform(
                                post("/api/v1/auth/login")
                                        .session(session)
                                        .header("X-XSRF-TOKEN", oldToken)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(login(PASSWORD)))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.id").value("u"))
                        .andExpect(jsonPath("$.permissions[0]").value("PROJECT_CREATE"))
                        .andReturn();
        assertNotEquals(oldId, session.getId());
        assertNotEquals(oldToken, token(login));
        assertFalse(login.getResponse().getContentAsString().contains(HASH));
        mvc.perform(post("/api/v1/auth/logout").session(session).header("X-XSRF-TOKEN", oldToken))
                .andExpect(status().isForbidden());
        mvc.perform(
                        post("/api/v1/auth/logout")
                                .session(session)
                                .header("X-XSRF-TOKEN", token(login)))
                .andExpect(status().isNoContent());
        assertTrue(session.isInvalid());
    }

    /**
     * 错误密码不创建已认证会话，也不回显密码或密码哈希。
     *
     * @throws Exception MVC 调用失败。
     */
    @Test
    void incorrectPasswordDoesNotAuthenticate() throws Exception {
        var bootstrap = bootstrap();
        var session = (MockHttpSession) bootstrap.getRequest().getSession(false);
        var result =
                mvc.perform(
                                post("/api/v1/auth/login")
                                        .session(session)
                                        .header("X-XSRF-TOKEN", token(bootstrap))
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(login("wrong-password")))
                        .andExpect(status().isUnauthorized())
                        .andReturn();
        assertNull(session.getAttribute(GovernanceSecurityConfiguration.SUBJECT));
        assertFalse(result.getResponse().getContentAsString().contains("wrong-password"));
    }

    /**
     * 禁用账号立即使已有会话失效，伪造身份头无法恢复权限。
     *
     * @throws Exception MVC 调用失败。
     */
    @Test
    void disabledAccountAndSpoofedHeadersCannotAuthenticate() throws Exception {
        var session = new MockHttpSession();
        session.setAttribute(GovernanceSecurityConfiguration.SUBJECT, "u");
        when(users.findById("u"))
                .thenReturn(
                        Optional.of(UserAccountEntity.builder().id("u").enabled(false).build()));
        mvc.perform(
                        get("/api/v1/auth/me")
                                .session(session)
                                .header("X-User-Id", "admin")
                                .header("X-Roles", "PROJECT_ADMIN"))
                .andExpect(status().isUnauthorized());
        assertTrue(session.isInvalid());
    }

    /**
     * 构造匿名会话及 CSRF。
     *
     * @return MVC 响应。
     * @throws Exception MVC 调用失败。
     */
    private MvcResult bootstrap() throws Exception {
        return mvc.perform(get("/api/v1/auth/me")).andExpect(status().isUnauthorized()).andReturn();
    }

    /**
     * 从测试响应读取原始令牌 Cookie。
     *
     * @param result MVC 响应。
     * @return 原始 CSRF。
     */
    private String token(MvcResult result) {
        return result.getResponse().getHeaders("Set-Cookie").stream()
                .filter(source -> source.startsWith("XSRF-TOKEN="))
                .findFirst()
                .orElseThrow()
                .split(";", 2)[0]
                .substring("XSRF-TOKEN=".length());
    }

    /**
     * 构造固定账号的测试登录 JSON。
     *
     * @param password 测试密码。
     * @return 请求 JSON。
     */
    private String login(String password) {
        return "{\"username\":\"developer\",\"password\":\"" + password + "\"}";
    }
}
