package com.hub.core.util;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.util.List;

public final class ContractChecks {
    private ContractChecks() {}

    public static String text(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, field + " must not be blank");
        }
        return value;
    }

    public static <T> T required(T value, String field) {
        if (value == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, field + " is required");
        }
        return value;
    }

    public static List<String> strings(List<String> values, String field) {
        required(values, field);
        values.forEach(value -> text(value, field + " entry"));
        return List.copyOf(values);
    }

    public static String hash(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "contentHash must be lowercase SHA-256 hex");
        }
        return value;
    }
}
