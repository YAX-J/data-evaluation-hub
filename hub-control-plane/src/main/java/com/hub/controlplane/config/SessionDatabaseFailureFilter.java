package com.hub.controlplane.config;

import com.hub.controlplane.controller.common.ApiExceptionHandler;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.filter.OncePerRequestFilter;

/** 位于 JDBC 会话过滤器外层，统一处理进入 MVC 前读取会话或保存会话时的数据库不可用错误。 */
@Component
@Profile("middleware")
@Order(SessionRepositoryFilter.DEFAULT_ORDER - 1)
@RequiredArgsConstructor
public class SessionDatabaseFailureFilter extends OncePerRequestFilter {

    /** 复用控制面安全错误响应，避免回显数据库地址及异常栈。 */
    private final ApiExceptionHandler errors;

    /**
     * 连接故障时拒绝访问，不将已登录用户降级为匿名用户，也不自动重试可能已经提交的写请求。
     *
     * @param request 当前请求。
     * @param response 当前响应。
     * @param chain 会话与安全过滤器链。
     * @throws ServletException 其他过滤器异常。
     * @throws IOException 响应写入失败。
     */
    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (CannotCreateTransactionException | TransactionSystemException | DataAccessResourceFailureException ex) {
            // 已向客户端发送的正文不能再追加 JSON 或覆盖状态。
            if (response.isCommitted()) {
                throw ex;
            }
            response.resetBuffer();
            errors.write(response, 503, "SERVICE_UNAVAILABLE", "持久化服务暂不可用");
        }
    }
}
