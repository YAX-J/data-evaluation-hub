package com.hub.pipeline.contract;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** JSON-only defensive snapshots and deterministic encoding, without a JSON runtime dependency. */
final class CanonicalJson {
    private CanonicalJson() {}

    static Map<String, Object> snapshot(Map<String, Object> value) {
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
            try {
                return new BigDecimal(number.toString()).stripTrailingZeros();
            } catch (NumberFormatException | ArithmeticException exception) {
                throw invalid("JSON numbers must have a finite, supported decimal representation");
            }
        }
        if (ancestors.put(value, Boolean.TRUE) != null) {
            throw invalid("Cyclic JSON payload");
        }
        try {
            if (value instanceof Map<?, ?> map) {
                var copy = new TreeMap<String, Object>();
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

    /** Input must already be normalized by snapshot. Map keys are sorted at every depth. */
    static String canonical(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String string) {
            var result = new StringBuilder("\"");
            for (int index = 0; index < string.length(); index++) {
                char character = string.charAt(index);
                if (character == '"' || character == '\\') {
                    result.append('\\').append(character);
                } else if (character < 0x20 || character > 0x7e) {
                    // Escape UTF-16 code units too, so malformed surrogates cannot collide via UTF-8 replacement.
                    result.append("\\u").append(String.format(java.util.Locale.ROOT, "%04x", (int) character));
                } else {
                    result.append(character);
                }
            }
            return result.append('"').toString();
        }
        if (value instanceof Map<?, ?> map) {
            var entries = new ArrayList<String>();
            map.forEach((key, item) -> entries.add(canonical(key) + ":" + canonical(item)));
            return "{" + String.join(",", entries) + "}";
        }
        if (value instanceof List<?> list) {
            return "[" + String.join(",", list.stream().map(CanonicalJson::canonical).toList()) + "]";
        }
        return value.toString();
    }

    private static HubException invalid(String message) {
        return new HubException(ErrorCode.INVALID_PAYLOAD, message);
    }
}
