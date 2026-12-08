package com.hub.controlplane.controller.auth;

import com.hub.controlplane.service.auth.SdkTokenService;
import com.hub.core.vo.auth.SessionVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** SDK 令牌交换入口，沿用会话建立与写请求 CSRF 校验。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
public class SdkSessionController {

    /** SDK 令牌验证与会话服务。 */
    private final SdkTokenService tokens;

    /**
     * 使用受控 Bearer 令牌交换普通项目会话。
     *
     * @param authorization 令牌凭证。
     * @param request 已经过 CSRF 过滤的请求。
     * @param response 发送轮换 Cookie 的响应。
     * @return 真实账号的会话视图。
     */
    @PostMapping("/api/v1/auth/token/session")
    public SessionVO exchange(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization,
            HttpServletRequest request,
            HttpServletResponse response) {
        return tokens.exchange(authorization, request, response);
    }
}
