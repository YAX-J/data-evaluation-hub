package com.hub.pipeline.controller.pipeline;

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

/** 加工接口统一安全错误，不把 SQL、插件异常或远程正文回显给用户。 */
@RestControllerAdvice
public class PipelineExceptionHandler {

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
                    case CONFLICT -> 409;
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
     * 仅允许输出节点插件字段的固定路径，不返回参数值、动态配置键或校验器原文。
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
        String message = "请求字段不满足接口约束";
        if (exception instanceof MethodArgumentNotValidException invalid) {
            for (var error : invalid.getBindingResult().getFieldErrors()) {
                String field = error.getField();
                if (field.matches("nodes\\[[0-9]{1,2}\\]\\.pluginId")) {
                    message = field + " 请填写本项目算子登记记录的 ID（UUID），可从插件登记响应的 id 获取";
                    break;
                }
            }
        }

        return ResponseEntity.unprocessableEntity()
                .body(new ApiErrorVO("INVALID_PAYLOAD", message, UUID.randomUUID().toString()));
    }
}
