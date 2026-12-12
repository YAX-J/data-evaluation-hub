package com.hub.controlplane.config;

import com.hub.controlplane.controller.common.ApiExceptionHandler;
import com.hub.controlplane.converter.auth.UserAccountConverter;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.controlplane.service.auth.AccountService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.context.NullSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.web.filter.OncePerRequestFilter;

/** 控制面安全边界：服务器端 CSRF、真实账号会话及 JDBC 会话持久化。 */
@Configuration(proxyBeanMethods = false)
@Profile("middleware")
@EnableConfigurationProperties(GovernanceProperties.class)
public class GovernanceSecurityConfiguration {

    /** 会话中仅保存稳定主体标识，不缓存角色和项目权限。 */
    public static final String SUBJECT = "hub.subject";

    /** SDK 令牌换取的会话绝对到期时间，使用 Unix 秒。 */
    public static final String SDK_SESSION_EXPIRY = "hub.sdkSessionExpiry";

    /**
     * 标准密码哈希器，密码不会以明文存储。
     *
     * @return BCrypt 编码器。
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    /**
     * 统一以 UTC 计算月度预算。
     *
     * @return UTC 时钟。
     */
    @Bean
    public Clock governanceClock() {
        return Clock.systemUTC();
    }

    /**
     * 会话 Cookie 默认启用 Secure，开发 HTTP 需显式配置。
     *
     * @param properties 安全配置。
     * @return 控制面独立会话序列化器。
     */
    @Bean
    public CookieSerializer cookieSerializer(GovernanceProperties properties) {
        var cookie = new DefaultCookieSerializer();
        cookie.setCookieName("HUB_SESSION");
        cookie.setCookiePath("/");
        cookie.setUseHttpOnlyCookie(true);
        cookie.setUseSecureCookie(properties.isSecureCookies());
        cookie.setSameSite("Lax");

        return cookie;
    }

    /**
     * 使用服务器会话保存预期 CSRF 值，避免仅比较两个客户端提供值。
     *
     * @return CSRF 仓库。
     */
    @Bean
    public CsrfTokenRepository csrfTokenRepository() {
        var repository = new HttpSessionCsrfTokenRepository();
        repository.setHeaderName("X-XSRF-TOKEN");

        return repository;
    }

    /**
     * 首次空库初始化真实管理员；多实例初始化通过数据库事务锁串行。
     *
     * @param accounts 账号业务服务。
     * @return 启动初始化任务。
     */
    @Bean
    public ApplicationRunner bootstrapAdministrator(AccountService accounts) {
        return arguments -> accounts.bootstrap();
    }

    /**
     * 业务接口使用 JSON 认证错误；内部接口额外由服务密钥与会话校验保护。
     *
     * @param http 安全构建器。
     * @param accounts 账号访问。
     * @param errors 安全错误输出。
     * @param repository 会话内 CSRF 仓库。
     * @return 已构建过滤器链。
     * @throws Exception 配置不合法时失败。
     */
    @Bean
    public SecurityFilterChain governanceSecurity(
            HttpSecurity http,
            UserAccountMapper accounts,
            ApiExceptionHandler errors,
            CsrfTokenRepository repository)
            throws Exception {
        return http.securityMatcher("/api/**", "/internal/**")
                .formLogin(formLoginConfigurer -> formLoginConfigurer.disable())
                .httpBasic(httpBasicConfigurer -> httpBasicConfigurer.disable())
                .logout(logoutConfigurer -> logoutConfigurer.disable())
                .requestCache(requestCacheConfigurer -> requestCacheConfigurer.disable())
                .securityContext(
                        securityContextConfigurer ->
                                securityContextConfigurer.securityContextRepository(
                                        new NullSecurityContextRepository()))
                .csrf(
                        csrfConfigurer ->
                                csrfConfigurer
                                        .csrfTokenRepository(repository)
                                        .csrfTokenRequestHandler(
                                                new CsrfTokenRequestAttributeHandler())
                                        .ignoringRequestMatchers("/internal/**"))
                .exceptionHandling(
                        exceptionHandlingConfigurer ->
                                exceptionHandlingConfigurer
                                        .authenticationEntryPoint(
                                                (req, res, entry) ->
                                                        errors.write(
                                                                res,
                                                                401,
                                                                "UNAUTHENTICATED",
                                                                "请先登录"))
                                        .accessDeniedHandler(
                                                (req, res, entry2) ->
                                                        errors.write(
                                                                res,
                                                                403,
                                                                "FORBIDDEN",
                                                                "权限不足或 CSRF 校验失败")))
                .authorizeHttpRequests(
                        authorizeHttpRequestsConfigurer ->
                                authorizeHttpRequestsConfigurer
                                        .requestMatchers(
                                                "/internal/v1/tasks/claim",
                                                "/internal/v1/projects/*/tasks/*/observations",
                                                "/internal/v1/projects/*/pipeline-tasks/**",
                                                "/internal/v1/projects/*/inference-tasks/*/samples",
                                                "/internal/v1/projects/*/evaluation-reporting/reconcile",
                                                "/internal/v1/projects/*/evaluation-reporting/gate-evidence/*",
                                                "/internal/v1/projects/*/inference-tasks/*/credential")
                                        .permitAll()
                                        .requestMatchers(
                                                "/api/v1/auth/me",
                                                "/api/v1/auth/login",
                                                "/api/v1/auth/registration",
                                                "/api/v1/auth/register",
                                                "/api/v1/auth/token/session")
                                        .permitAll()
                                        .anyRequest()
                                        .authenticated())
                .addFilterBefore(
                        new AccountSessionFilter(accounts, errors),
                        AnonymousAuthenticationFilter.class)
                .build();
    }

    /** 每次请求重新查询账号有效性，拒绝外部身份头及已禁用账号。 */
    @RequiredArgsConstructor
    private static final class AccountSessionFilter extends OncePerRequestFilter {

        /** 控制面的账号仓库。 */
        private final UserAccountMapper accounts;

        /** 安全错误输出。 */
        private final ApiExceptionHandler errors;

        /**
         * 从服务器会话解析主体，框架在请求结束后清理安全上下文。
         *
         * @param request 当前请求。
         * @param response 当前响应。
         * @param chain 后续过滤器。
         * @throws ServletException Servlet 错误。
         * @throws IOException 输出错误。
         */
        @Override
        protected void doFilterInternal(
                HttpServletRequest request,
                HttpServletResponse response,
                FilterChain chain)
                throws ServletException, IOException {
            var session = request.getSession(false);

            if (session != null && session.getAttribute(SUBJECT) instanceof String id) {
                if (session.getAttribute(SDK_SESSION_EXPIRY) instanceof Long expiry
                        && Instant.now().getEpochSecond() >= expiry) {
                    session.invalidate();
                    chain.doFilter(request, response);
                    return;
                }
                try {
                    var account =
                            UserAccountConverter.account(accounts.findById(id))
                                    .filter(firstValue -> firstValue.isEnabled());

                    if (account.isPresent()) {
                        SecurityContextHolder.getContext()
                                .setAuthentication(
                                        UsernamePasswordAuthenticationToken.authenticated(
                                                id, null, List.of()));
                    } else {
                        session.invalidate();
                    }
                } catch (DataAccessException exception) {
                    errors.write(response, 503, "SERVICE_UNAVAILABLE", "认证服务暂不可用");
                    return;
                }
            }
            chain.doFilter(request, response);
        }
    }
}
