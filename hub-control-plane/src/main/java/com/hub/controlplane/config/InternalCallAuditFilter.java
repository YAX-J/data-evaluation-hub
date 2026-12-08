package com.hub.controlplane.config;

import com.hub.controlplane.service.auth.InternalCaller;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 内部调用审计过滤器，只处理 {@code /internal/**}。
 *
 * <p>每次调用记录调用方标识、HTTP 方法、不含查询串的路径、路径中的项目标识、响应状态码、
 * 耗时以及允许/拒绝结果。禁止记录 {@code X-Hub-Service-Token}、Cookie、查询参数或请求正文；
 * 调用方标识只输出已知服务名或 {@code unknown}，不回显任意外部文本。
 *
 * <p>选择应用日志而不是 {@code project_audit_events}：内部调用未必绑定单一项目，
 * 且异步 Worker 会高频轮询，写入项目审计表会污染真实业务审计并被轮询记录淹没。
 */
@Component
@Profile("middleware")
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class InternalCallAuditFilter extends OncePerRequestFilter {

    /** 内部调用审计日志。 */
    private static final Logger LOG = LoggerFactory.getLogger(InternalCallAuditFilter.class);

    /** 只从明确的内部项目路径提取项目标识。 */
    private static final Pattern PROJECT_PATH =
            Pattern.compile("^/internal/v1/projects/([A-Za-z0-9_-]{1,128})(?:/|$)");

    /** 路径写入日志的最大长度，避免异常长路径放大日志。 */
    private static final int MAX_PATH_LENGTH = 512;

    /**
     * 只审计内部接口，公开 API 与探活不进入本过滤器。
     *
     * @param request 当前请求。
     * @return 非 {@code /internal/} 请求返回 true。
     */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/internal/");
    }

    /**
     * 在内部请求前后计时并输出结构化审计字段，异常由后续异常处理器映射为状态码。
     *
     * @param request 当前内部请求。
     * @param response 当前响应。
     * @param chain 后续过滤器与控制器。
     * @throws ServletException Servlet 错误。
     * @throws IOException 响应写入失败。
     */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain)
            throws ServletException, IOException {
        long started = System.nanoTime();
        String caller = InternalCaller.auditName(request.getHeader("X-Hub-Service"));
        String path = safePath(request.getRequestURI());
        String projectId = projectId(path);

        try {
            chain.doFilter(request, response);
        } finally {
            long durationMillis = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
            int status = response.getStatus();
            LOG.info(
                    "internal_call caller={} method={} path={} projectId={} status={} durationMs={} result={}",
                    caller,
                    request.getMethod(),
                    path,
                    projectId,
                    status,
                    durationMillis,
                    result(status));
        }
    }

    /**
     * 清除控制字符并限制长度，避免把外部输入的路径原样写入日志。
     *
     * @param path 原始请求路径。
     * @return 可安全写入日志的路径。
     */
    private String safePath(String path) {
        if (path == null || path.isBlank()) {
            return "-";
        }

        String cleaned = path.replaceAll("\\p{Cntrl}", "");

        return cleaned.length() <= MAX_PATH_LENGTH ? cleaned : cleaned.substring(0, MAX_PATH_LENGTH);
    }

    /**
     * 从路径中提取项目标识。
     *
     * @param path 已清理的请求路径。
     * @return 项目标识；路径不含项目时返回 {@code -}。
     */
    private String projectId(String path) {
        Matcher matcher = PROJECT_PATH.matcher(path);

        return matcher.find() ? matcher.group(1) : "-";
    }

    /**
     * 把响应状态收敛为审计结果，认证拒绝与业务错误分开标记。
     *
     * @param status HTTP 状态码。
     * @return {@code ALLOWED}、{@code DENIED} 或 {@code ERROR}。
     */
    private String result(int status) {
        if (status < 400) {
            return "ALLOWED";
        }
        if (status == HttpServletResponse.SC_UNAUTHORIZED
                || status == HttpServletResponse.SC_FORBIDDEN
                || status == HttpServletResponse.SC_SERVICE_UNAVAILABLE) {
            return "DENIED";
        }

        return "ERROR";
    }
}
