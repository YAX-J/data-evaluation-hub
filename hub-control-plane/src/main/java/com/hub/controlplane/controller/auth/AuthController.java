package com.hub.controlplane.controller.auth;

import com.hub.controlplane.config.GovernanceSecurityConfiguration;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.auth.LoginThrottleService;
import com.hub.controlplane.service.auth.SessionCsrfService;
import com.hub.core.dto.auth.CreateUserRequest;
import com.hub.core.dto.auth.LoginRequest;
import com.hub.core.vo.auth.SessionVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 真实账号会话入口，登录与退出使用服务器端 CSRF 并轮换会话标识。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/api/v1")
public class AuthController {

    /** 账号业务服务。 */
    private final AccountService accounts;

    /** 同源 CSRF 管理。 */
    private final SessionCsrfService csrf;

    /** 多实例共享的登录尝试限流。 */
    private final LoginThrottleService throttle;

    /**
     * 初始化 CSRF 并读取当前账号，未登录也先下发 CSRF Cookie。
     *
     * @param request 当前请求。
     * @param response 当前响应。
     * @return 当前会话视图。
     */
    @GetMapping("/auth/me")
    public SessionVO me(HttpServletRequest request, HttpServletResponse response) {
        csrf.expose(request, response);
        return accounts.view(accounts.current());
    }

    /**
     * 校验真实账号并防止会话固定攻击，权限每次请求重新计算。
     *
     * @param body 登录资料。
     * @param request 当前请求。
     * @param response 当前响应。
     * @return 当前账号视图。
     */
    @PostMapping("/auth/login")
    public SessionVO login(
            @Valid @RequestBody LoginRequest body,
            HttpServletRequest request,
            HttpServletResponse response) {
        throttle.acquire(body.getUsername(), request.getRemoteAddr());
        var account = accounts.authenticate(body);
        var session = request.getSession(true);
        request.changeSessionId();
        session.removeAttribute(GovernanceSecurityConfiguration.SDK_SESSION_EXPIRY);
        session.setAttribute(GovernanceSecurityConfiguration.SUBJECT, account.getId());
        session.setAttribute(
                FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, account.getId());
        csrf.rotate(request, response);

        return accounts.view(account);
    }

    /**
     * 退出后失效服务器会话并生成新的匿名 CSRF，旧会话不可再使用。
     *
     * @param request 当前请求。
     * @param response 当前响应。
     */
    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(HttpServletRequest request, HttpServletResponse response) {
        var session = request.getSession(false);

        if (session != null) {
            session.invalidate();
        }
        csrf.rotate(request, response);
    }

    /**
     * 组织管理员创建成员可绑定的真实账号，不授予项目访问权。
     *
     * @param request 账号创建资料。
     * @return 无密码账号视图。
     */
    @PostMapping("/users")
    public SessionVO createUser(@Valid @RequestBody CreateUserRequest request) {
        return accounts.create(request);
    }
}
