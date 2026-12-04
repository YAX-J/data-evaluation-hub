package com.hub.core.exception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.hub.core.enums.ErrorCode;
import org.junit.jupiter.api.Test;

/** 领域异常测试，验证错误码、消息和原始原因的保留行为。 */
class HubExceptionTest {

    /** 验证领域异常保留错误码、可读消息及可选原始原因，并拒绝缺失错误码。 */
    @Test
    void preservesStableCodeReadableMessageAndOptionalCause() {
        var cause = new IllegalArgumentException("failure");
        var exception = new HubException(ErrorCode.INVALID_ARGUMENT, "Invalid contract", cause);
        assertEquals(ErrorCode.INVALID_ARGUMENT, exception.getErrorCode());
        assertEquals("Invalid contract", exception.getMessage());
        assertSame(cause, exception.getCause());
        assertNull(new HubException(ErrorCode.INVALID_PAYLOAD, "Invalid payload").getCause());
        assertThrows(NullPointerException.class, () -> new HubException(null, "Missing code"));
    }
}
