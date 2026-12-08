package com.hub.controlplane.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.hub.controlplane.config.InternalCallAuditFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 验证内部调用审计只记录调用方、路径和结果，绝不记录服务密钥。 */
class InternalCallAuditFilterTest {

    /** 测试专用服务密钥，必须不出现在任何审计日志中。 */
    private static final String TOKEN = "audit-test-service-secret-at-least-32-characters";

    /** 构造只作用于内部接口的过滤器。 */
    private final InternalCallAuditFilter filter = new InternalCallAuditFilter();

    /**
     * 允许的调用记录调用方、路径、项目、耗时与结果，且不包含 token 和查询串。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void recordsCallerAndPathWithoutToken() throws Exception {
        var request =
                new MockHttpServletRequest(
                        "POST", "/internal/v1/projects/project-a/pipeline-tasks/task-a/input");
        request.addHeader("X-Hub-Service", "hub-pipeline");
        request.addHeader("X-Hub-Service-Token", TOKEN);
        request.setQueryString("token=" + TOKEN);
        var response = new MockHttpServletResponse();
        FilterChain chain =
                (servletRequest, servletResponse) ->
                        ((HttpServletResponse) servletResponse).setStatus(200);
        var appender = attach();

        try {
            filter.doFilter(request, response, chain);
        } finally {
            detach(appender);
        }

        List<ILoggingEvent> events = List.copyOf(appender.list);
        assertEquals(1, events.size());
        String message = events.getFirst().getFormattedMessage();
        assertTrue(message.contains("caller=hub-pipeline"));
        assertTrue(message.contains("path=/internal/v1/projects/project-a/pipeline-tasks/task-a/input"));
        assertTrue(message.contains("projectId=project-a"));
        assertTrue(message.contains("result=ALLOWED"));
        assertFalse(message.contains(TOKEN));
        assertFalse(message.contains("token="));
    }

    /**
     * 拒绝的调用标记 DENIED，未知调用方标识收敛为 unknown，不回显任意外部文本。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void recordsDeniedResultAndNormalizesUnknownCaller() throws Exception {
        var request =
                new MockHttpServletRequest(
                        "POST", "/internal/v1/projects/project-b/evaluation-reporting/samples");
        request.addHeader("X-Hub-Service", "forged-caller");
        request.addHeader("X-Hub-Service-Token", TOKEN);
        var response = new MockHttpServletResponse();
        FilterChain chain =
                (servletRequest, servletResponse) ->
                        ((HttpServletResponse) servletResponse).setStatus(403);
        var appender = attach();

        try {
            filter.doFilter(request, response, chain);
        } finally {
            detach(appender);
        }

        List<ILoggingEvent> events = List.copyOf(appender.list);
        assertEquals(1, events.size());
        String message = events.getFirst().getFormattedMessage();
        assertTrue(message.contains("caller=unknown"));
        assertTrue(message.contains("projectId=project-b"));
        assertTrue(message.contains("result=DENIED"));
        assertFalse(message.contains("forged-caller"));
        assertFalse(message.contains(TOKEN));
    }

    /**
     * 公开 API 不属于内部审计范围。
     *
     * @throws Exception 过滤器失败。
     */
    @Test
    void ignoresNonInternalPaths() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/projects/project-a/tasks");
        request.addHeader("X-Hub-Service", "hub-pipeline");
        request.addHeader("X-Hub-Service-Token", TOKEN);
        var response = new MockHttpServletResponse();
        FilterChain chain =
                (servletRequest, servletResponse) ->
                        ((HttpServletResponse) servletResponse).setStatus(200);
        var appender = attach();

        try {
            filter.doFilter(request, response, chain);
        } finally {
            detach(appender);
        }

        assertTrue(appender.list.isEmpty());
    }

    /**
     * 把内存日志追加器挂到审计过滤器上。
     *
     * @return 已启动的追加器。
     */
    private ListAppender<ILoggingEvent> attach() {
        var logger = (Logger) LoggerFactory.getLogger(InternalCallAuditFilter.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);

        return appender;
    }

    /**
     * 移除内存追加器，避免影响其他测试。
     *
     * @param appender 已挂载的追加器。
     */
    private void detach(ListAppender<ILoggingEvent> appender) {
        var logger = (Logger) LoggerFactory.getLogger(InternalCallAuditFilter.class);
        logger.detachAppender(appender);
    }
}
