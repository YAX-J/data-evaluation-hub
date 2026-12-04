package com.hub.core.exception;

import com.hub.core.enums.ErrorCode;
import java.util.Objects;
import lombok.Getter;

/** 统一领域异常基类，携带稳定错误码、可读消息及可选的原始异常原因。 */
public class HubException extends RuntimeException {

    /** 稳定领域错误码，由调用方映射为协议层响应。 */
    @Getter
    private final ErrorCode errorCode;

    /**
     * 构建携带错误码、消息及可选原始原因的领域异常。
     *
     * @param errorCode 稳定领域错误码，由调用方映射为协议层响应。
     * @param message 不包含敏感正文的可读异常消息。
     * @throws NullPointerException 错误码为空时抛出。
     */
    public HubException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
    }

    /**
     * 构建携带错误码、消息及可选原始原因的领域异常。
     *
     * @param errorCode 稳定领域错误码，由调用方映射为协议层响应。
     * @param message 不包含敏感正文的可读异常消息。
     * @param cause 需要保留的原始异常原因。
     * @throws NullPointerException 错误码为空时抛出。
     */
    public HubException(
            ErrorCode errorCode,
            String message,
            Throwable cause) {
        super(message, cause);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
    }
}
