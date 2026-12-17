package com.hub.controlplane.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.hub.controlplane.config.GovernanceProperties;
import com.hub.controlplane.config.GovernanceSecurityConfiguration;
import com.hub.controlplane.controller.auth.AuthController;
import com.hub.controlplane.controller.common.ApiExceptionHandler;
import com.hub.controlplane.converter.auth.UserAccountConverter;
import com.hub.controlplane.entity.auth.UserAccountEntity;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.controlplane.mapper.auth.RegistrationInviteMapper;
import com.hub.controlplane.service.auth.LoginThrottleService;
import com.hub.controlplane.service.auth.SessionCsrfService;
import com.hub.controlplane.service.impl.auth.AccountServiceImpl;
import com.hub.core.bo.auth.UserAccount;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.CannotCreateTransactionException;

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

    /** 每个用例单独决定是否开放注册。 */
    @Autowired
    private GovernanceProperties properties;

    /** 仅替换持久化，认证与 CSRF 业务不使用成功桩。 */
    @MockBean
    private UserAccountMapper users;

    /** 一次性凭证消费由真实 PostgreSQL 集成测试覆盖。 */
    @MockBean
    private RegistrationInviteMapper invites;

    /** 当前用例只验证认证协议，分布式限流在真实数据库测试中验证。 */
    @MockBean
    private LoginThrottleService throttle;

    /** 配置一个真实哈希的启用账号。 */
    @BeforeEach
    void account() {
        properties.setSelfRegistrationEnabled(false);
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
     * 新事务无法取得连接时不返回数据库详情，也不建立认证会话。
     *
     * @throws Exception MVC 调用失败。
     */
    @Test
    void reportsUnavailableWhenDatabaseConnectionCannotBeAcquired() throws Exception {
        var bootstrap = bootstrap();
        var session = (MockHttpSession) bootstrap.getRequest().getSession(false);
        when(users.findByLogin("developer")).thenThrow(new CannotCreateTransactionException("private-db"));

        mvc.perform(post("/api/v1/auth/login")
                        .session(session)
                        .header("X-XSRF-TOKEN", token(bootstrap))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(login(PASSWORD)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
                .andExpect(jsonPath("$.message").value("持久化服务暂不可用"));
        mvc.perform(get("/api/v1/auth/me").session(session)).andExpect(status().isUnauthorized());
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
     * 默认关闭，开放后注册依旧需要匿名会话的 CSRF。
     *
     * @throws Exception MVC 调用失败。
     */
    @Test
    void registrationRequiresDeploymentOptInAndCsrf() throws Exception {
        mvc.perform(get("/api/v1/auth/registration"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").value(false));
        mvc.perform(registration(bootstrap(), registrationBody()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("当前部署未开放自助注册"));

        properties.setSelfRegistrationEnabled(true);
        mvc.perform(get("/api/v1/auth/registration"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").value(true));
        mvc.perform(
                        post("/api/v1/auth/register")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(registrationBody()))
                .andExpect(status().isForbidden());
        verify(users, never()).insert(any(UserAccountEntity.class));
        verify(throttle, never()).acquireRegistration(any());
    }

    /**
     * 注册只写入普通账号，保存 BCrypt 哈希，随后可走正常登录流程。
     *
     * @throws Exception MVC 调用失败。
     */
    @Test
    void registeredAccountCanLogInWithoutInheritedPrivileges() throws Exception {
        properties.setSelfRegistrationEnabled(true);
        when(invites.consume(any(), any())).thenReturn(1);
        var bootstrap = bootstrap();
        var body = registrationBody().replace("}", ",\"projectCreator\":true,\"platformAdmin\":true}");
        var register = mvc.perform(registration(bootstrap, body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.permissions").isEmpty())
                .andExpect(jsonPath("$.email").value("new@example.test"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andReturn();
        var session = (MockHttpSession) register.getRequest().getSession(false);
        assertNull(session.getAttribute(GovernanceSecurityConfiguration.SUBJECT));

        var savedAccount = ArgumentCaptor.forClass(UserAccountEntity.class);
        verify(users).insert(savedAccount.capture());
        var entity = savedAccount.getValue();
        assertTrue(new BCryptPasswordEncoder().matches(PASSWORD, entity.getPasswordHash()));
        assertFalse(register.getResponse().getContentAsString().contains(entity.getPasswordHash()));
        when(users.findByLogin("new-user")).thenReturn(Optional.of(entity));

        mvc.perform(
                        post("/api/v1/auth/login")
                                .session(session)
                                .header("X-XSRF-TOKEN", token(bootstrap))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(login(PASSWORD).replace("developer", "new-user")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(entity.getId()))
                .andExpect(jsonPath("$.permissions").isEmpty());
    }

    /**
     * 账号冲突、无效密码及超出注册频率均不会写入账号。
     *
     * @throws Exception MVC 调用失败。
     */
    @Test
    void invalidDuplicateAndRateLimitedRegistrationsCannotWriteAccounts() throws Exception {
        properties.setSelfRegistrationEnabled(true);
        mvc.perform(registration(bootstrap(), registrationBody())).andExpect(status().isForbidden());
        when(invites.consume(any(), any())).thenReturn(1);
        mvc.perform(registration(bootstrap(), registrationBody().replace("New-User", "DEVELOPER")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));
        mvc.perform(registration(bootstrap(), registrationBody().replace(PASSWORD, "汉".repeat(25))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.message").value("密码的 UTF-8 编码长度不能超过 72 字节"));
        mvc.perform(registration(bootstrap(), registrationBody().replace(PASSWORD, "short")))
                .andExpect(status().isBadRequest());

        doThrow(new HubException(ErrorCode.RATE_LIMITED, "注册尝试过于频繁"))
                .when(throttle)
                .acquireRegistration(any());
        mvc.perform(registration(bootstrap(), registrationBody()))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
        verify(users, never()).insert(any(UserAccountEntity.class));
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
     * 注册开关关闭时，管理员得到部署提示；开启时，普通用户得到权限提示。
     *
     * @throws Exception MVC 调用失败。
     */
    @Test
    void distinguishesClosedRegistrationFromMissingInvitePermission() throws Exception {
        var bootstrap = bootstrap();
        var session = (MockHttpSession) bootstrap.getRequest().getSession(false);
        session.setAttribute(GovernanceSecurityConfiguration.SUBJECT, "u");
        var user = new UserAccount("u", "developer", "开发者", "dev@example.test", HASH, true, true, true);
        when(users.findById("u")).thenReturn(Optional.of(UserAccountConverter.entity(user)));

        mvc.perform(invitation(session, token(bootstrap)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("当前部署未开放自助注册"));

        properties.setSelfRegistrationEnabled(true);
        user.setPlatformAdmin(false);
        when(users.findById("u")).thenReturn(Optional.of(UserAccountConverter.entity(user)));
        mvc.perform(invitation(session, token(bootstrap)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("当前账号不能签发注册邀请"));
        verify(invites, never()).issue(any(), any(), any(), any());
    }

    /**
     * 构造带有效会话和防伪令牌的邀请请求。
     *
     * @param session 已认证会话。
     * @param csrf 防伪令牌。
     * @return 邀请请求。
     */
    private MockHttpServletRequestBuilder invitation(MockHttpSession session, String csrf) {
        return post("/api/v1/users/registration-invitations")
                .session(session)
                .header("X-XSRF-TOKEN", csrf)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"invite@example.test\"}");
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

    /**
     * 生成合法注册资料，包含需要规范化的账号名和邮箱。
     *
     * @return 测试用 JSON。
     */
    private String registrationBody() {
        return """
                {"username":"New-User","name":"新用户","email":"New@example.test","password":"%s","invitationCode":"%s"}
                """.formatted(PASSWORD, "a".repeat(43));
    }

    /**
     * 以初始化过 CSRF 的匿名会话发起注册。
     *
     * @param bootstrap 匿名初始化响应。
     * @param body 测试注册资料。
     * @return 注册请求。
     */
    private MockHttpServletRequestBuilder registration(MvcResult bootstrap, String body) {
        return post("/api/v1/auth/register")
                .session((MockHttpSession) bootstrap.getRequest().getSession(false))
                .header("X-XSRF-TOKEN", token(bootstrap))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }
}
