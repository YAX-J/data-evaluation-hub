package com.hub.controlplane.registry;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.controlplane.service.registry.PluginSchemaValidator;
import com.hub.core.exception.HubException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 离线 Schema 的真实正常、异常及安全边界。 */
class PluginSchemaValidatorTest {

    /** 真实内置元 Schema 可以校验数字范围及必填项，不回显输入。 */
    @Test
    void validatesAndOnlyReturnsSafeConstraints() {
        var validator = new PluginSchemaValidator();
        var schema =
                Map.<String, Object>of(
                        "type",
                        "object",
                        "properties",
                        Map.of("limit", Map.of("type", "integer", "minimum", 1)),
                        "required",
                        List.of("limit"),
                        "additionalProperties",
                        false);
        validator.requireSchema(schema);
        assertTrue(validator.validate(schema, Map.of("limit", 2)).isValid());
        var invalid = validator.validate(schema, Map.of("limit", "sensitive-input"));
        assertFalse(invalid.isValid());
        assertFalse(invalid.toString().contains("sensitive-input"));
        assertFalse(validator.validate(schema, Map.of()).isValid());
        assertFalse(validator.validate(schema, Map.of("limit", 0)).isValid());
    }

    /** 外部引用、递归引用、自定义元 Schema 和非法元类型均关闭目录。 */
    @Test
    void rejectsReferencesInvalidAndOversizedSchemas() {
        var schema2 = new PluginSchemaValidator();
        for (var schema :
                List.of(
                        Map.<String, Object>of("$ref", "http://127.0.0.1:1/secret"),
                        Map.<String, Object>of("$ref", "#"),
                        Map.<String, Object>of("$dynamicRef", "#secret"),
                        Map.<String, Object>of("$recursiveRef", "#"),
                        Map.<String, Object>of("$id", "https://example.invalid/schema"),
                        Map.<String, Object>of("properties", Map.of("x", Map.of("$ref", "#"))),
                        Map.<String, Object>of("$schema", "https://example.invalid/meta"),
                        Map.<String, Object>of("type", "not-a-json-type"),
                        Map.<String, Object>of("description", "x".repeat(65537)))) {
            assertThrows(HubException.class, () -> schema2.requireSchema(schema));
        }
        assertThrows(HubException.class, () -> schema2.requireSchema(null));
        assertThrows(
                HubException.class,
                () -> schema2.validate(Map.of(), Map.of("x", "a".repeat(65537))));
    }

    /** 验证深度上限同时作用于配置和契约，并且空配置不被伪装为有效对象。 */
    @Test
    void rejectsDeepSchemasAndParametersWithoutEchoingInput() {
        var validator = new PluginSchemaValidator();
        Map<String, Object> deep = Map.of("private-value", "sensitive-input");
        for (int level = 0; level < 33; level++) {
            deep = Map.of("child", deep);
        }
        var nested = deep;
        var schemaError = assertThrows(HubException.class, () -> validator.requireSchema(nested));
        var parameterError =
                assertThrows(HubException.class, () -> validator.validate(Map.of(), nested));
        assertFalse(schemaError.getMessage().contains("sensitive-input"));
        assertFalse(parameterError.getMessage().contains("sensitive-input"));
        assertThrows(HubException.class, () -> validator.validate(Map.of(), null));
    }
}
