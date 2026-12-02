package com.hub.core.util;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Structural JSON field validation and defensive copying for immutable model payloads. */
public final class PayloadSnapshot {
    private PayloadSnapshot() {}

    public static Map<String, Object> snapshot(Map<String, Object> value) {
        if (value == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "payload is required");
        }
        @SuppressWarnings("unchecked")
        var result = (Map<String, Object>) freeze(value, new IdentityHashMap<>(), 0);
        return result;
    }

    private static Object freeze(Object value, IdentityHashMap<Object, Boolean> ancestors, int depth) {
        if (depth > 128) {
            throw invalid("JSON nesting exceeds 128 levels");
        }
        if (value == null || value instanceof String || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Number number) {
            if (!(number instanceof Byte || number instanceof Short || number instanceof Integer
                    || number instanceof Long || number instanceof Float || number instanceof Double
                    || number instanceof BigInteger || number instanceof BigDecimal)) {
                throw invalid("Unsupported JSON number type");
            }
            if ((number instanceof Double d && !Double.isFinite(d))
                    || (number instanceof Float f && !Float.isFinite(f))) {
                throw invalid("JSON numbers must be finite");
            }
            return number;
        }
        if (ancestors.put(value, Boolean.TRUE) != null) {
            throw invalid("Cyclic JSON payload");
        }
        try {
            if (value instanceof Map<?, ?> map) {
                var copy = new LinkedHashMap<String, Object>();
                for (var entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) {
                        throw invalid("JSON object keys must be strings");
                    }
                    copy.put(key, freeze(entry.getValue(), ancestors, depth + 1));
                }
                return Collections.unmodifiableMap(copy);
            }
            if (value instanceof List<?> list) {
                var copy = new ArrayList<>();
                for (Object item : list) {
                    copy.add(freeze(item, ancestors, depth + 1));
                }
                return Collections.unmodifiableList(copy);
            }
            throw invalid("Payload values must be JSON scalars, maps or lists");
        } finally {
            ancestors.remove(value);
        }
    }

    private static HubException invalid(String message) {
        return new HubException(ErrorCode.INVALID_PAYLOAD, message);
    }
}
