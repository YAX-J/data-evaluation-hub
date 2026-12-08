package com.hub.eval.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.dto.auth.AuthorizationRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.ApiErrorVO;
import feign.FeignException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 本服务独立验证原会话和项目 RBAC，直连端口也不能借助伪造身份头访问。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
@EnableConfigurationProperties(AuthorizationProperties.class)
@RequiredArgsConstructor
public class ProjectAuthorizationFilter extends OncePerRequestFilter {

    /** 仅识别明确的项目路径，编码分隔符和非法租户标识拒绝放行。 */
    private static final Pattern PATH =
            Pattern.compile("^/api/v1/projects/([A-Za-z0-9_-]{1,128})(/.*)?$");

    /** 仅精确的联机门禁入口由专用 CI 凭证认证。 */
    private static final Pattern GATE_WEBHOOK = Pattern.compile(
            "^/api/v1/projects/[A-Za-z0-9_-]{1,128}/gates/[A-Za-z0-9_-]{1,128}"
                    + "/webhooks/(gitlab|jenkins)/[A-Za-z0-9_-]{1,60}$");

    /** 本服务调用控制面的受控配置。 */
    private final AuthorizationProperties properties;

    /** 未启用内部客户端时保持拒绝访问。 */
    private final ObjectProvider<ControlPlaneClient> clients;

    /** 安全错误 JSON 编解码。 */
    private final ObjectMapper mapper;

    /**
     * 对每个项目请求向控制面验证当前主体及所需权限，授权失败保留安全状态码。
     *
     * @param request 当前请求。
     * @param response 当前响应。
     * @param chain 后续业务入口。
     * @throws ServletException Servlet 错误。
     * @throws IOException 响应写入失败。
     */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();

        if (!path.startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }

        var match = PATH.matcher(path);

        if (!match.matches()) {
            reject(response, 403, "FORBIDDEN", "业务请求必须指定有效项目");
            return;
        }

        if ("POST".equals(request.getMethod()) && GATE_WEBHOOK.matcher(path).matches()) {
            chain.doFilter(request, response);
            return;
        }

        String cookie = request.getHeader("Cookie");

        if (request.getCookies() == null
                || Arrays.stream(request.getCookies())
                        .noneMatch(
                                context ->
                                        context.getName().equals("HUB_SESSION")
                                                && !context.getValue().isBlank())) {
            reject(response, 401, "UNAUTHENTICATED", "请先登录");
            return;
        }

        String token = properties.getInternalToken();
        var client = clients.getIfAvailable();

        if (token == null || token.length() < 32 || client == null) {
            reject(response, 503, "SERVICE_UNAVAILABLE", "项目授权服务尚未配置");
            return;
        }

        boolean write = !Set.of("GET", "HEAD", "OPTIONS").contains(request.getMethod());
        Permission permission = permission(path, write);

        try {
            var subject =
                    client.authorize(
                            token,
                            cookie,
                            request.getHeader("X-XSRF-TOKEN"),
                            new AuthorizationRequest(match.group(1), permission, write));

            if (subject == null || subject.getId() == null || subject.getId().isBlank()) {
                reject(response, 503, "SERVICE_UNAVAILABLE", "授权响应不完整");
                return;
            }
            // 仅从已认证的控制面响应构建上下文，不读取外部主体、角色或项目头。
            request.setAttribute("hub.subject", subject.getId());
            request.setAttribute("hub.authorizedProject", match.group(1));
            request.setAttribute("hub.authorizedPermission", permission);
        } catch (FeignException exception) {
            int status = exception.status();

            if (!Set.of(401, 403, 404, 429).contains(status)) {
                status = 503;
            }

            String errorCode =
                    switch (status) {
                        case 401 -> "UNAUTHENTICATED";
                        case 503 -> "SERVICE_UNAVAILABLE";
                        default -> "FORBIDDEN";
                    };
            reject(response, status, errorCode, status == 503 ? "项目授权服务暂不可用" : "会话无效或没有项目操作权限");

            return;
        }
        chain.doFilter(request, response);
    }

    /**
     * 服务入口核对控制面已验证的项目信息和当前权限。
     *
     * @param request 经认证过滤器处理的请求。
     * @param project 业务操作项目。
     * @param permission 服务入口要求的权限。
     */
    public static void require(HttpServletRequest request, String project, Permission permission) {
        if (!project.equals(request.getAttribute("hub.authorizedProject"))
                || permission != request.getAttribute("hub.authorizedPermission")) {
            throw new HubException(ErrorCode.FORBIDDEN, "没有当前项目操作权限");
        }
    }

    /**
     * 根据本服务拥有的业务域选择所需权限，读操作也检查项目成员关系。
     *
     * @param path 请求路径。
     * @param write 是否修改操作。
     * @return 所需项目权限。
     */
    private Permission permission(String path, boolean write) {
        String[] segments = path.split("/");
        String domain = segments.length > 5 ? segments[5] : "";
        if (domain.equals("arena")) {
            String resource = segments.length > 6 ? segments[6] : "";
            String operation = segments.length > 7 ? segments[7] : "";
            return resource.equals("next") || operation.equals("votes")
                    ? Permission.ARENA_REVIEW : Permission.EVAL_WRITE;
        }
        if (!write) {
            return Permission.PROJECT_READ;
        }

        // 只按项目后的第一个业务段判定，资源 ID 恰好叫 arena 或 suts 不改变权限。
        if (domain.equals("gates") || domain.equals("gate-results")) {
            return Permission.GATE_WRITE;
        }
        if (domain.equals("suts")) {
            return Permission.SUT_WRITE;
        }
        if (domain.equals("evaluations") && segments.length > 7 && segments[7].equals("feedback")) {
            return Permission.DATASET_WRITE;
        }

        return Permission.EVAL_WRITE;
    }

    /**
     * 输出统一安全错误，不透传内部异常或服务密钥。
     *
     * @param response 当前响应。
     * @param status HTTP 状态码。
     * @param code 稳定错误码。
     * @param message 安全文案。
     * @throws IOException 输出失败。
     */
    private void reject(
            HttpServletResponse response,
            int status,
            String code,
            String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        mapper.writeValue(
                response.getOutputStream(),
                new ApiErrorVO(code, message, UUID.randomUUID().toString()));
    }
}
