package com.hub.eval.controller.sut;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.ApiErrorVO;
import feign.FeignException;
import jakarta.validation.ConstraintViolationException;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

/** 推理接口统一安全错误，不把 SQL、插件异常或远程正文回显给用户。 */
@RestControllerAdvice
public class SutExceptionHandler {

    /** 仅识别已知远端错误码，响应始终使用本地安全文案。 */
    private static final ObjectMapper ERRORS = new ObjectMapper();

    /**
     * 保留稳定领域错误码及语义状态。
     *
     * @param exception 已经过边界校验的领域错误。
     * @return 安全错误响应。
     */
    @ExceptionHandler(HubException.class)
    public ResponseEntity<ApiErrorVO> domain(HubException exception) {
        int status =
                switch (exception.getErrorCode()) {
                    case UNAUTHENTICATED -> 401;
                    case FORBIDDEN -> 403;
                    case NOT_FOUND -> 404;
                    case CONFLICT, PRIVACY_EVIDENCE_REQUIRED -> 409;
                    case QUOTA_EXCEEDED, RATE_LIMITED -> 429;
                    case SERVICE_UNAVAILABLE -> 503;
                    default -> 422;
                };
        return ResponseEntity.status(status)
                .body(
                        new ApiErrorVO(
                                exception.getErrorCode().name(),
                                exception.getMessage(),
                                UUID.randomUUID().toString()));
    }

    /**
     * 远程鉴权、预算或固定输入失败时保留语义，不回显远程响应正文。
     *
     * @param exception 控制面调用错误。
     * @return 安全错误。
     */
    @ExceptionHandler(FeignException.class)
    public ResponseEntity<ApiErrorVO> remote(FeignException exception) {
        if (exception.status() == 409 && needsPrivacyEvidence(exception.contentUTF8())) {
            return domain(new HubException(ErrorCode.PRIVACY_EVIDENCE_REQUIRED,
                    "评测版本缺少隐私证据，请到数据集版本列表补录隐私确认或发布新版本后重试。"));
        }
        int status =
                Set.of(401, 403, 404, 409, 422, 429).contains(exception.status())
                        ? exception.status()
                        : 503;
        return ResponseEntity.status(status)
                .body(
                        new ApiErrorVO(
                                "CONTROL_PLANE_REJECTED",
                                "控制面拒绝当前操作或暂不可用",
                                UUID.randomUUID().toString()));
    }

    /**
     * 只识别约定的历史隐私错误，其他上游正文沿用通用错误处理。
     *
     * @param body 上游错误正文。
     * @return 控制面明确要求恢复隐私证据时为真。
     */
    private boolean needsPrivacyEvidence(String body) {
        if (body.isBlank() || body.length() > 4096) {
            return false;
        }
        try {
            var node = ERRORS.readTree(body);
            return node != null && ErrorCode.PRIVACY_EVIDENCE_REQUIRED.name().equals(node.path("code").asText());
        } catch (JsonProcessingException exception) {
            return false;
        }
    }

    /**
     * 请求约束失败只返回固定文案，禁止带出原始配置。
     *
     * @param exception 参数绑定或校验错误。
     * @return 参数错误响应。
     */
    @ExceptionHandler({
        MethodArgumentNotValidException.class,
        ConstraintViolationException.class,
        HttpMessageNotReadableException.class,
        HandlerMethodValidationException.class
    })
    public ResponseEntity<ApiErrorVO> invalid(Exception exception) {
        return ResponseEntity.unprocessableEntity()
                .body(
                        new ApiErrorVO(
                                "INVALID_PAYLOAD", "请求字段不满足接口约束", UUID.randomUUID().toString()));
    }
}
