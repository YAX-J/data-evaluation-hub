package com.hub.infra.security;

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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 本服务独立验证原会话和项目 RBAC，直连端口也不能借助伪造身份头访问。
 *
 * <p>会话、服务身份、CSRF 与失败关闭语义由共享实现统一维护；路径到权限的差异通过
 * {@link ProjectPermissionResolver} 由各服务注入，避免不同服务授权策略漂移。
 */
public class ProjectAuthorizationFilter extends OncePerRequestFilter {

    /** 仅识别明确的项目路径，编码分隔符和非法租户标识拒绝放行。 */
    private static final Pattern PATH =
            Pattern.compile("^/api/v1/projects/([A-Za-z0-9_-]{1,128})(/.*)?$");

    /** 控制面返回这些状态码时原样透出，其余失败统一收敛为 503。 */
    private static final Set<Integer> FEIGN_PASSTHROUGH = Set.of(401, 403, 404, 429);

    /** 本服务调用控制面的受控配置。 */
    private final AuthorizationProperties properties;

    /** 未启用内部客户端时保持拒绝访问。 */
    private final ObjectProvider<ControlPlaneClient> clients;

    /** 安全错误 JSON 编解码。 */
    private final ObjectMapper mapper;

    /** 本服务的请求路径权限映射策略。 */
    private final ProjectPermissionResolver permissionResolver;

    /**
     * 创建共享项目授权过滤器。
     *
     * @param properties 受控服务身份配置。
     * @param clients 可选控制面客户端，未装配时失败关闭。
     * @param mapper 安全错误 JSON 编解码。
     * @param permissionResolver 本服务的请求路径权限映射策略。
     */
    public ProjectAuthorizationFilter(
            AuthorizationProperties properties,
            ObjectProvider<ControlPlaneClient> clients,
            ObjectMapper mapper,
            ProjectPermissionResolver permissionResolver) {
        this.properties = properties;
        this.clients = clients;
        this.mapper = mapper;
        this.permissionResolver = permissionResolver;
    }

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

        String method = request.getMethod();
        Permission permission = permissionResolver.resolve(method, path);

        // 策略返回 null 表示该入口由服务自身的专用凭证认证，直接进入业务链。
        if (permission == null) {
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
        String serviceId = properties.getServiceId();
        var client = clients.getIfAvailable();

        if (token == null
                || token.length() < 32
                || serviceId == null
                || serviceId.isBlank()
                || client == null) {
            reject(response, 503, "SERVICE_UNAVAILABLE", "项目授权服务尚未配置");
            return;
        }

        boolean write = ProjectPermissionResolver.isWrite(method);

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

            // 保留 401/403/404/429 的原始语义，其余（含 5xx 与畸形响应）统一为 503，失败关闭。
            if (!FEIGN_PASSTHROUGH.contains(status)) {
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
     * @throws HubException 项目或权限与已授权上下文不一致时抛出。
     */
    public static void require(HttpServletRequest request, String project, Permission permission) {
        if (!project.equals(request.getAttribute("hub.authorizedProject"))
                || permission != request.getAttribute("hub.authorizedPermission")) {
            throw new HubException(ErrorCode.FORBIDDEN, "没有当前项目操作权限");
        }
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
