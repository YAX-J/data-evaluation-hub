package com.hub.pipeline.contract;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** 流水线内部的 JSON 规范化与确定性编码工具，供内容指纹计算使用。 */
final class CanonicalJson {

    /** 禁止实例化该工具类。 */
    private CanonicalJson() {}

    /**
     * 复制并规范化 JSON 载荷，统一数值表示并递归排序对象键。
     *
     * @param value 待规范化的 JSON 对象。
     * @return 可供确定性编码使用的不可变规范化载荷。
     * @throws com.hub.core.exception.HubException JSON 值无法安全规范化时抛出。
     */
    static Map<String, Object> snapshot(Map<String, Object> value) {
        if (value == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "payload is required");
        }

        @SuppressWarnings("unchecked")
        var result = (Map<String, Object>) freeze(value, new IdentityHashMap<>(), 0);

        return result;
    }

    /**
     * 递归复制并规范化 JSON 值，识别当前路径中的循环引用并限制嵌套深度。
     *
     * @param value 当前递归节点的 JSON 值。
     * @param ancestors 当前递归路径中的对象集合，用于识别循环引用。
     * @param depth 当前嵌套深度。
     * @return 规范化后的不可变 JSON 值。
     * @throws com.hub.core.exception.HubException JSON 值无法安全规范化时抛出。
     */
    private static Object freeze(
            Object value,
            IdentityHashMap<Object, Boolean> ancestors,
            int depth) {
        if (depth > 128) {
            throw invalid("JSON nesting exceeds 128 levels");
        }
        if (value == null || value instanceof String || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Number number) {
            if (!(number instanceof Byte
                    || number instanceof Short
                    || number instanceof Integer
                    || number instanceof Long
                    || number instanceof Float
                    || number instanceof Double
                    || number instanceof BigInteger
                    || number instanceof BigDecimal)) {
                throw invalid("Unsupported JSON number type");
            }

            try {
                // 等值数值统一表示，使 1、1.0 等输入获得相同的内容编码。
                return new BigDecimal(number.toString()).stripTrailingZeros();
            } catch (NumberFormatException | ArithmeticException exception) {
                throw invalid("JSON numbers must have a finite, supported decimal representation");
            }
        }
        // 仅记录当前递归路径，允许共享无环子对象，同时拒绝循环引用。
        if (ancestors.put(value, Boolean.TRUE) != null) {
            throw invalid("Cyclic JSON payload");
        }

        try {
            if (value instanceof Map<?, ?> map) {
                // 对每层对象键排序；数组顺序始终保留。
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

    /**
     * 把已规范化的 JSON 值编码为确定性文本；调用前必须先执行规范化复制。
     *
     * @param value 已完成数值规范化和对象键排序的 JSON 值。
     * @return 按 v1 指纹协议使用的确定性 JSON 文本。
     */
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
                    // 按 UTF-16 单元转义，避免异常代理项在 UTF-8 替换后产生相同编码。
                    result.append("\\u")
                            .append(String.format(Locale.ROOT, "%04x", (int) character));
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
            return "["
                    + String.join(",", list.stream().map(CanonicalJson::canonical).toList())
                    + "]";
        }

        return value.toString();
    }

    /**
     * 创建不回显载荷正文的统一字段或结构校验异常。
     *
     * @param message 不包含敏感正文的可读异常消息。
     * @return 携带对应领域错误码的异常对象。
     */
    private static HubException invalid(String message) {
        return new HubException(ErrorCode.INVALID_PAYLOAD, message);
    }
}
