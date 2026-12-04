package com.hub.controlplane.service.auth;

import com.hub.controlplane.config.GovernanceProperties;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.stereotype.Service;

/** 将服务器端 CSRF 值安全发布给同源 SPA，并校验跨服务写请求。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class SessionCsrfService {

    /** 服务器会话中的预期令牌。 */
    private final CsrfTokenRepository repository;

    /** 安全 Cookie 配置。 */
    private final GovernanceProperties properties;

    /**
     * 即使尚未登录也初始化 CSRF；令牌只来源于服务器会话。
     *
     * @param request 当前请求。
     * @param response 当前响应。
     */
    public void expose(HttpServletRequest request, HttpServletResponse response) {
        var token = repository.loadDeferredToken(request, response).get();
        cookie(response, token.getToken());
    }

    /**
     * 登录和退出后轮换 CSRF，调用方负责轮换或失效会话。
     *
     * @param request 当前请求。
     * @param response 当前响应。
     */
    public void rotate(HttpServletRequest request, HttpServletResponse response) {
        var token = repository.generateToken(request);
        repository.saveToken(token, request, response);
        cookie(response, token.getToken());
    }

    /**
     * 内部服务转发写请求时再次检查原会话的 CSRF。
     *
     * @param request 带原始会话 Cookie 与 CSRF 头的内部请求。
     */
    public void verify(HttpServletRequest request) {
        var token = repository.loadToken(request);
        String actual = request.getHeader("X-XSRF-TOKEN");

        if (token == null
                || actual == null
                || !MessageDigest.isEqual(
                        token.getToken().getBytes(StandardCharsets.UTF_8),
                        actual.getBytes(StandardCharsets.UTF_8))) {
            throw new HubException(ErrorCode.FORBIDDEN, "CSRF 校验失败");
        }
    }

    /**
     * 下发允许 JavaScript 读取的同源令牌 Cookie。
     *
     * @param response 当前响应。
     * @param value CSRF 原始令牌。
     */
    private void cookie(HttpServletResponse response, String value) {
        response.addHeader(
                HttpHeaders.SET_COOKIE,
                ResponseCookie.from("XSRF-TOKEN", value)
                        .httpOnly(false)
                        .secure(properties.isSecureCookies())
                        .sameSite("Lax")
                        .path("/")
                        .build()
                        .toString());
    }
}
