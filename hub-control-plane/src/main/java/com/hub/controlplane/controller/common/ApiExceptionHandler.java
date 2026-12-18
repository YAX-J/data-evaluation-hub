package com.hub.controlplane.controller.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.ApiErrorVO;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import java.io.IOException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/** HTTP 错误边界：仅输出安全文案，不泄露 SQL、密码、请求正文或异常栈。 */
@RestControllerAdvice
@RequiredArgsConstructor
public class ApiExceptionHandler {

    /**
     * 文件超过配置上界时返回安全的明确错误，不能被误报为正常导入。
     *
     * @param exception 上传大小限制错误。
     * @return 不包含原始 multipart 内容的错误。
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiErrorVO> uploadLimit(MaxUploadSizeExceededException exception) {
        return ResponseEntity.status(413).body(error("INVALID_ARGUMENT", "上传文件不能超过一百 MiB"));
    }

    /** JSON 序列化器。 */
    private final ObjectMapper mapper;

    /**
     * 映射领域错误。
     *
     * @param exception 领域异常。
     * @return 正确状态码的安全响应。
     */
    @ExceptionHandler(HubException.class)
    public ResponseEntity<ApiErrorVO> domain(HubException exception) {
        return ResponseEntity.status(status(exception.getErrorCode()))
                .body(error(exception.getErrorCode().name(), exception.getMessage()));
    }

    /**
     * 请求格式或字段校验不合法时不回显原始请求。
     *
     * @param exception 校验或解析异常。
     * @return 参数错误。
     */
    @ExceptionHandler({
        MethodArgumentNotValidException.class,
        ConstraintViolationException.class,
        HandlerMethodValidationException.class,
        HttpMessageNotReadableException.class,
        MethodArgumentTypeMismatchException.class,
        MissingRequestHeaderException.class
    })
    public ResponseEntity<ApiErrorVO> invalid(Exception exception) {
        return ResponseEntity.badRequest().body(error("INVALID_ARGUMENT", "请求格式或字段不合法"));
    }

    /**
     * 数据库故障拒绝降级放行。连接中断时回滚异常可能覆盖原始访问错误，统一返回 503，唯一性冲突返回 409。
     *
     * @param exception 数据访问错误。
     * @return 不包含 SQL 的错误。
     */
    @ExceptionHandler({
        DataAccessException.class,
        CannotCreateTransactionException.class,
        TransactionSystemException.class
    })
    public ResponseEntity<ApiErrorVO> database(RuntimeException exception) {
        boolean conflict = exception instanceof DuplicateKeyException;
        return ResponseEntity.status(conflict ? 409 : 503)
                .body(
                        error(
                                conflict ? "CONFLICT" : "SERVICE_UNAVAILABLE",
                                conflict ? "资源已存在" : "持久化服务暂不可用"));
    }

    /**
     * 为过滤器层输出同一格式的错误。
     *
     * @param response 当前响应。
     * @param status HTTP 状态码。
     * @param code 稳定错误码。
     * @param message 安全文案。
     * @throws IOException 响应写入失败。
     */
    public void write(
            HttpServletResponse response,
            int status,
            String code,
            String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        mapper.writeValue(response.getOutputStream(), error(code, message));
    }

    /**
     * 生成本服务请求标识，不信任外部传入值。
     *
     * @param code 错误码。
     * @param message 安全文案。
     * @return 错误载体。
     */
    private ApiErrorVO error(String code, String message) {
        return new ApiErrorVO(code, message, UUID.randomUUID().toString());
    }

    /**
     * 将稳定领域错误映射为协议状态。
     *
     * @param code 领域错误码。
     * @return HTTP 状态码。
     */
    private int status(ErrorCode code) {
        return switch (code) {
            case SUT_CAPABILITY_MISMATCH -> 422;
            case UNAUTHENTICATED -> 401;
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
            case CONFLICT, PRIVACY_EVIDENCE_REQUIRED, DATASET_VERSION_NOT_READY,
                    EVALUATION_SPLIT_INVALID, LEAKAGE_SCAN_REQUIRED -> 409;
            case QUOTA_EXCEEDED, RATE_LIMITED -> 429;
            case SERVICE_UNAVAILABLE -> 503;
            default -> 422;
        };
    }
}
