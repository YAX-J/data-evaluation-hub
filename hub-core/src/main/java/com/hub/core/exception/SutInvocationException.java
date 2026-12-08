package com.hub.core.exception;

import com.hub.core.enums.ErrorCode;
import lombok.Getter;

/** 单条推理的安全错误，禁止附加可能含鉴权或样本正文的下游异常。 */
@Getter
public class SutInvocationException extends HubException {

    /** 适配器安全错误标识。 */
    private final String reason;

    /** 当前样本是否允许再试。 */
    private final boolean retryable;

    /**
     * 创建可安全上报的固定错误。
     *
     * @param reason 稳定错误标识。
     * @param retryable 是否可重试。
     * @param message 固定安全文案。
     */
    public SutInvocationException(String reason, boolean retryable, String message) {
        super(ErrorCode.SERVICE_UNAVAILABLE, message);
        this.reason = reason;
        this.retryable = retryable;
    }
}
