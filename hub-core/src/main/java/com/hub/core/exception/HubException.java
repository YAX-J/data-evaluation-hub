package com.hub.core.exception;

import com.hub.core.enums.ErrorCode;
import java.util.Objects;
import lombok.Getter;

public class HubException extends RuntimeException {
    @Getter
    private final ErrorCode errorCode;

    public HubException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
    }

    public HubException(ErrorCode errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
    }
}
