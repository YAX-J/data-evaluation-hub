package com.hub.eval.sut;

import com.hub.core.vo.sut.PredictionResult;
import java.math.BigInteger;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** 将 REST 输出中的单组用量观测写入标准预测，不遍历或累加分项。 */
final class RestUsageMapping {

    /** 用量字段均使用与响应映射相同的有界单值路径。 */
    private static final Map<String, Object> PATH = Map.of(
            "type", "string", "minLength", 2, "maxLength", 512);

    /** 可选用量配置的字段白名单。 */
    private static final Map<String, Object> FIELDS = Map.of(
            "inputTokens", PATH, "outputTokens", PATH, "totalTokens", PATH, "usageComplete", PATH);

    /** 输入与输出必须成对声明，实际响应可以缺失。 */
    private static final List<String> REQUIRED = List.of("inputTokens", "outputTokens");

    /** 提供给适配器目录的配置定义。 */
    static final Map<String, Object> SCHEMA = Map.of(
            "type", "object", "properties", FIELDS, "required", REQUIRED, "additionalProperties", false);

    /** 禁止实例化。 */
    private RestUsageMapping() {}

    /**
     * 登记时拒绝未声明的用途、重复计数路径及动态查询。
     *
     * @param config REST 适配器配置。
     */
    static void validate(Map<String, Object> config) {
        if (!config.containsKey("usageMapping")) {
            return;
        }
        if (!(config.get("usageMapping") instanceof Map<?, ?> paths)
                || !paths.keySet().containsAll(REQUIRED) || !FIELDS.keySet().containsAll(paths.keySet())) {
            throw AbstractSutAdapter.invalid();
        }
        var seen = new HashSet<String>();
        for (Object value : paths.values()) {
            if (!(value instanceof String path) || path.length() < 2 || path.length() > 512 || !seen.add(path)) {
                throw AbstractSutAdapter.invalid();
            }
            try {
                LimitedJsonPath.validate(path);
            } catch (RuntimeException exception) {
                throw AbstractSutAdapter.invalid();
            }
        }
    }

    /**
     * 从已选定的响应对象读取已知计数，明确区分未报告和真实零值。
     *
     * @param paths 已校验的用量映射。
     * @param output 按响应路径选出的对象。
     * @param prediction 当前预测的构建器。
     * @throws com.hub.core.exception.SutInvocationException 类型、范围或合计错误。
     */
    static void apply(
            Map<?, ?> paths,
            Map<String, Object> output,
            PredictionResult.PredictionResultBuilder prediction) {
        Long input = count(read(paths, output, "inputTokens"));
        Long emitted = count(read(paths, output, "outputTokens"));
        Long total = count(read(paths, output, "totalTokens"));
        Object complete = read(paths, output, "usageComplete");
        if (complete != null && !(complete instanceof Boolean)) {
            throw SutCalls.failure("SUT_INVALID_USAGE");
        }

        // 即使未声明总量，输入和输出之和也必须能安全写入单次预算增量。
        long knownInput = input == null ? 0L : input;
        long knownOutput = emitted == null ? 0L : emitted;
        if (knownInput > Long.MAX_VALUE - knownOutput) {
            throw SutCalls.failure("SUT_INVALID_USAGE");
        }
        long known = knownInput + knownOutput;
        boolean both = input != null && emitted != null;
        if (total != null && (total < known || (both && total != known))) {
            throw SutCalls.failure("SUT_INVALID_USAGE");
        }

        // 合计只做交叉校验，不从差额推算缺失字段，也不把分模型明细再计一次。
        prediction.inputTokens(input).outputTokens(emitted).usageComplete(both
                && (!paths.containsKey("totalTokens") || total != null)
                && (!paths.containsKey("usageComplete") || Boolean.TRUE.equals(complete)));
    }

    /**
     * 只读取显式配置的路径。
     *
     * @param paths 已校验的用量映射。
     * @param output 选定的输出对象。
     * @param field 计量字段。
     * @return 原始值，未配置或未报告时为空。
     */
    private static Object read(Map<?, ?> paths, Map<String, Object> output, String field) {
        return paths.get(field) instanceof String path ? LimitedJsonPath.optional(output, path) : null;
    }

    /**
     * 仅接受可无损表示为非负长整数的 JSON 整数，禁止字符串解析和浮点截断。
     *
     * @param value 响应原始值。
     * @return 可空计数。
     */
    private static Long count(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Integer || value instanceof Long
                || (value instanceof BigInteger integer && integer.bitLength() <= 63)) {
            long tokens = ((Number) value).longValue();
            if (tokens >= 0) {
                return tokens;
            }
        }
        throw SutCalls.failure("SUT_INVALID_USAGE");
    }
}
