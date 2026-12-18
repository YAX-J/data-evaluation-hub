package com.hub.eval.controller.sut;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.ApiErrorVO;
import feign.FeignException;
import jakarta.validation.ConstraintViolationException;
import java.util.Map;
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
    private static final ObjectMapper ERRORS = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    /** 仅控制面明确返回冲突时使用此白名单，禁止输出上游消息和追踪标识。 */
    private static final Map<ErrorCode, String> CONFLICT_MESSAGES = Map.of(
            ErrorCode.PRIVACY_EVIDENCE_REQUIRED, "评测版本缺少隐私证据，请到数据集版本列表补录隐私确认或发布新版本后重试。",
            ErrorCode.DATASET_VERSION_NOT_READY, "请选择已完成导入、通过隐私审核并已发布的数据集版本。",
            ErrorCode.EVALUATION_SPLIT_INVALID, "请选择非空的 EVAL/GOLD 发布版本，不能包含 TRAIN 分区。",
            ErrorCode.LEAKAGE_SCAN_REQUIRED, "防泄漏扫描未完成、未通过或已过期，请核对训练基线和扫描策略后重新扫描。");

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
        int status = exception.status();
        if (status == 409) {
            var code = conflictCode(exception.contentUTF8());
            if (code != null) {
                return domain(new HubException(code, CONFLICT_MESSAGES.get(code)));
            }
        }
        if (!Set.of(401, 403, 404, 409, 422, 429).contains(status)) {
            return domain(new HubException(ErrorCode.SERVICE_UNAVAILABLE, "控制面服务暂不可用，请稍后重试。"));
        }
        return ResponseEntity.status(status)
                .body(
                        new ApiErrorVO(
                                "CONTROL_PLANE_REJECTED",
                                "控制面拒绝当前操作",
                                UUID.randomUUID().toString()));
    }

    /**
     * 从有界响应中提取约定的业务冲突，其他正文沿用通用错误处理。
     *
     * @param body 上游错误正文。
     * @return 白名单内的错误码，其他情况返回 null。
     */
    private ErrorCode conflictCode(String body) {
        if (body == null || body.isBlank() || body.length() > 4096) {
            return null;
        }

        try {
            var name = ERRORS.readTree(body).path("code").textValue();
            return CONFLICT_MESSAGES.keySet().stream()
                    .filter(code -> code.name().equals(name))
                    .findFirst()
                    .orElse(null);
        } catch (JsonProcessingException exception) {
            return null;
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
