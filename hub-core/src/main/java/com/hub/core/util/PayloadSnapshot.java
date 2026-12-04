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

/** 模型载荷的结构校验和深层防御性复制工具，保留数值类型与对象字段顺序。 */
public final class PayloadSnapshot {

    /** 禁止实例化该工具类。 */
    private PayloadSnapshot() {}

    /**
     * 校验 JSON 载荷结构并进行深层复制，保留原始数值类型和字段顺序。
     *
     * @param value 待校验并复制的 JSON 对象。
     * @return 与调用方可变对象隔离的不可变载荷。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static Map<String, Object> snapshot(Map<String, Object> value) {
        if (value == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "payload is required");
        }

        @SuppressWarnings("unchecked")
        var result = (Map<String, Object>) freeze(value, new IdentityHashMap<>(), 0);

        return result;
    }

    /**
     * 逐个复制 JSON 对象，并返回不可修改的轨迹对象列表。
     *
     * @param values 待检查并复制的列表。
     * @return 深层不可修改的 JSON 对象列表。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static List<Map<String, Object>> maps(List<Map<String, Object>> values) {
        ContractChecks.required(values, "JSON object list");
        return values.stream().map(PayloadSnapshot::snapshot).toList();
    }

    /**
     * 递归复制 JSON 值并检查类型、有限数值、循环引用和嵌套深度。
     *
     * @param value 当前递归节点的 JSON 值。
     * @param ancestors 当前递归路径中的对象集合，用于识别循环引用。
     * @param depth 当前嵌套深度。
     * @return 通过结构检查的不可变 JSON 值。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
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
            if ((number instanceof Double doubleValue && !Double.isFinite(doubleValue))
                    || (number instanceof Float floatValue && !Float.isFinite(floatValue))) {
                throw invalid("JSON numbers must be finite");
            }

            // 这里只检查数值合法性并保留类型，数值规范化属于业务模块。
            return number;
        }
        // 仅记录当前递归路径，避免把共享但无环的子对象误判为循环。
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
