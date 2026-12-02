package com.hub.core.exception;

import com.hub.core.enums.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HubExceptionTest {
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
