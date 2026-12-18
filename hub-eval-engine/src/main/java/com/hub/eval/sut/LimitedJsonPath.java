package com.hub.eval.sut;

import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.PathNotFoundException;
import java.util.LinkedHashMap;
import java.util.Map;

/** 接受有界、确定的 JSONPath 字段与下标访问，禁止正则过滤及递归遍历。 */
public final class LimitedJsonPath {

    /** REST、Agent 与 gRPC 共用的映射配置。 */
    static final Map<String, Object> MAPPING_SCHEMA = Map.of(
            "requestPath", Map.of("type", "string"), "responsePath", Map.of("type", "string"),
            "requestTemplate", Map.of("type", "object", "maxProperties", 32,
                    "additionalProperties", Map.of("type", "string")));

    /** 禁止实例化。 */
    private LimitedJsonPath() {}

    /**
     * 验证仅定位到唯一值的 JSONPath。
     *
     * @param path 受控路径。
     */
    static void validate(String path) {
        if (!path.matches("\\$(?:(?:\\.[A-Za-z_][A-Za-z0-9_-]*)|(?:\\[[0-9]{1,6}\\]))*")) {
            throw new IllegalArgumentException();
        }
        JsonPath.compile(path);
    }

    /**
     * 提取对象或保留单值到标准输出字段。
     *
     * @param input 响应对象。
     * @param path 可选路径。
     * @return 标准对象结果。
     */
    static Map<String, Object> object(Map<String, Object> input, String path) {
        Object value = path == null ? input : read(input, path);
        if (value instanceof Map<?, ?> values) {
            @SuppressWarnings("unchecked")
            var result = (Map<String, Object>) values;
            return result;
        }
        if (value == null) {
            throw SutCalls.failure("SUT_INVALID_RESPONSE");
        }
        return Map.of("value", value);
    }

    /**
     * 将样本投影为请求对象，支持为每个上游字段声明来源。
     *
     * @param input 原始样本。
     * @param parameters 已校验映射。
     * @return 请求对象。
     */
    static Map<String, Object> request(Map<String, Object> input, Map<String, Object> parameters) {
        if (parameters.get("requestTemplate") instanceof Map<?, ?> template) {
            Map<String, Object> mapped = new LinkedHashMap<>();
            template.forEach((field, path) -> mapped.put((String) field, read(input, (String) path)));
            return mapped;
        }
        return object(input, AbstractSutAdapter.text(parameters, "requestPath"));
    }

    /**
     * 读取可选观测。路径缺失与显式空值均为未报告，其他解析错误不能吞掉。
     *
     * @param input 响应映射后的输出对象。
     * @param path 通过受限路径校验的表达式。
     * @return 提取值，未报告时为空。
     */
    static Object optional(Map<String, Object> input, String path) {
        try {
            return JsonPath.read(input, path);
        } catch (PathNotFoundException exception) {
            return null;
        }
    }

    /**
     * 安全提取已通过约束的单值路径。
     *
     * @param input 数据对象。
     * @param path 受限 JSONPath。
     * @return 定位值。
     */
    public static Object read(Map<String, Object> input, String path) {
        validate(path);
        try {
            return JsonPath.read(input, path);
        } catch (PathNotFoundException exception) {
            throw SutCalls.failure("SUT_MAPPING_NOT_FOUND");
        }
    }
}
