package com.hub.controlplane.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.controlplane.config.SessionDatabaseFailureFilter;
import com.hub.controlplane.controller.common.ApiExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.CannotCreateTransactionException;

/** 验证 JDBC 会话异常的响应边界，避免未提交的成功正文或数据库详情泄漏。 */
class SessionDatabaseFailureFilterTest {

    /** 与生产过滤器相同的错误序列化入口。 */
    private final ObjectMapper mapper = new ObjectMapper();

    /** 待测会话过滤器。 */
    private final SessionDatabaseFailureFilter filter =
            new SessionDatabaseFailureFilter(new ApiExceptionHandler(mapper));

    /**
     * 保存会话失败时清掉尚未发出的正文，返回统一的安全错误。
     *
     * @throws Exception 过滤或错误解析失败。
     */
    @Test
    void replacesBufferedResponseWithSafeFailure() throws Exception {
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(), response, (request, output) -> {
            output.getOutputStream().print("partial");
            throw new DataAccessResourceFailureException("private-db");
        });

        assertEquals(503, response.getStatus());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        var body = mapper.readTree(response.getContentAsByteArray());
        assertEquals("SERVICE_UNAVAILABLE", body.required("code").asText());
        assertFalse(body.toString().contains("private-db"));
    }

    /** 一旦响应已提交，禁止追加第二段错误正文。 */
    @Test
    void preservesCommittedResponse() {
        var response = new MockHttpServletResponse();
        response.setCommitted(true);
        var failure = new CannotCreateTransactionException("transaction");
        assertSame(failure, assertThrows(CannotCreateTransactionException.class, () ->
                filter.doFilter(new MockHttpServletRequest(), response, (request, output) -> {
                    throw failure;
                })));
        assertEquals(0, response.getContentAsByteArray().length);
    }

    /** 非连接类错误应沿原异常路径处理，不能误报为停库。 */
    @Test
    void doesNotMaskIntegrityErrors() {
        var failure = new DuplicateKeyException("conflict");
        assertSame(failure, assertThrows(DuplicateKeyException.class, () ->
                filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), (request, output) -> {
                    throw failure;
                })));
    }
}
