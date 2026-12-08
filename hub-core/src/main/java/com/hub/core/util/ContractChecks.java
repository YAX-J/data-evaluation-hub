package com.hub.core.util;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 模型字段约束工具，统一检查空值、数值范围及集合元素，不执行业务流程。 */
public final class ContractChecks {

    /** 禁止实例化该工具类。 */
    private ContractChecks() {}

    /**
     * 检查必填文本是否为空引用或空白。
     *
     * @param value 待检查的文本。
     * @param field 用于错误消息的字段名称。
     * @return 通过检查的原始文本。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static String text(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, field + " must not be blank");
        }
        return value;
    }

    /**
     * 检查必填字段是否为空引用。
     *
     * @param <T> 待检查字段的类型。
     * @param value 待检查非空引用的字段值。
     * @param field 用于错误消息的字段名称。
     * @return 通过检查的原始字段值。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static <T> T required(T value, String field) {
        if (value == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, field + " is required");
        }
        return value;
    }

    /**
     * 检查字符串列表及元素，并创建不可修改的防御性副本。
     *
     * @param values 待检查并复制的列表。
     * @param field 用于错误消息的字段名称。
     * @return 不可修改的字符串列表。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static List<String> strings(List<String> values, String field) {
        required(values, field);
        values.forEach(value -> text(value, field + " entry"));

        return List.copyOf(values);
    }

    /**
     * 检查必填映射并创建保留原始迭代顺序的不可修改防御性副本。
     *
     * @param <K> 映射键的类型。
     * @param <V> 映射值的类型。
     * @param values 待检查并复制的映射。
     * @param field 用于错误消息的字段名称。
     * @return 保留原始迭代顺序的不可修改映射。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static <K, V> Map<K, V> map(Map<K, V> values, String field) {
        required(values, field);

        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /**
     * 检查内容指纹是否符合 SHA-256 小写十六进制格式，不校验对应内容。
     *
     * @param value 待检查格式的内容指纹。
     * @return 通过格式检查的指纹文本。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static String hash(String value) {
        if (value == null || !value.matches("[0-9a-f]{64}")) {
            throw new HubException(
                    ErrorCode.INVALID_ARGUMENT, "contentHash must be lowercase SHA-256 hex");
        }
        return value;
    }

    /**
     * 检查列表及元素均非空引用，并创建不可修改的副本。
     *
     * @param <T> 列表元素的类型。
     * @param values 待检查并复制的列表。
     * @param field 用于错误消息的字段名称。
     * @return 不可修改的元素列表。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static <T> List<T> elements(List<T> values, String field) {
        required(values, field);
        values.forEach(value -> required(value, field + " entry"));

        return List.copyOf(values);
    }

    /**
     * 检查列表至少包含一个非空引用元素，并创建不可修改的副本。
     *
     * @param <T> 列表元素的类型。
     * @param values 待检查并复制的列表。
     * @param field 用于错误消息的字段名称。
     * @return 非空且不可修改的列表。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static <T> List<T> nonEmptyElements(List<T> values, String field) {
        var copy = elements(values, field);

        if (copy.isEmpty()) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, field + " must not be empty");
        }

        return copy;
    }

    /**
     * 检查计数或耗时是否为非负数。
     *
     * @param value 待检查的计数或耗时。
     * @param field 用于错误消息的字段名称。
     * @return 通过检查的原始数值。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static long nonNegative(long value, String field) {
        if (value < 0) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, field + " must be nonnegative");
        }
        return value;
    }

    /**
     * 检查可选计数；未知值保留为空，已知值必须非负。
     *
     * @param value 可为空的计数值。
     * @param field 用于错误消息的字段名称。
     * @return 原始计数，或表示未知的空引用。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static Long optionalCount(Long value, String field) {
        return value == null ? null : nonNegative(value, field);
    }

    /**
     * 检查浮点值是否为有限数，拒绝 NaN 和正负无穷大。
     *
     * @param value 待检查的浮点值。
     * @param field 用于错误消息的字段名称。
     * @return 通过检查的有限数值。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static double finite(double value, String field) {
        if (!Double.isFinite(value)) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, field + " must be finite");
        }
        return value;
    }

    /**
     * 检查可选浮点值；未知值保留为空，已知值必须有限。
     *
     * @param value 可为空的浮点值。
     * @param field 用于错误消息的字段名称。
     * @return 有限数值或表示未知的空引用。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static Double optionalNumber(Double value, String field) {
        return value == null ? null : finite(value, field);
    }

    /**
     * 检查必填数值是否有限且位于指定闭区间。
     *
     * @param value 待检查范围的必填数值。
     * @param minimum 允许范围的下界，包含该值。
     * @param maximum 允许范围的上界，包含该值。
     * @param field 用于错误消息的字段名称。
     * @return 通过范围检查的数值。
     * @throws com.hub.core.exception.HubException 字段或结构不满足约束时抛出。
     */
    public static double range(
            Double value,
            double minimum,
            double maximum,
            String field) {
        double checked = finite(required(value, field), field);

        if (checked < minimum || checked > maximum) {
            throw new HubException(
                    ErrorCode.INVALID_ARGUMENT, field + " is outside its allowed range");
        }

        return checked;
    }
}
