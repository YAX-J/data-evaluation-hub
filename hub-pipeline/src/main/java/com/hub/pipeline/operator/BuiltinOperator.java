package com.hub.pipeline.operator;

import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.spi.pipeline.DataOperator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import java.io.Serial;
import java.io.Serializable;
import java.util.List;
import java.util.Map;

/** 统一内置算子的版本和离线配置约束。 */
public abstract class BuiltinOperator
        implements DataOperator, PluginDescriptorProvider, Serializable {

    /** Java 序列化版本。 */
    @Serial
    private static final long serialVersionUID = 1L;

    /** {@inheritDoc} */
    @Override
    public String version() {
        return "1.0.0";
    }

    /**
     * 构造封闭的 JSON Schema，所有配置字段均由部署声明。
     *
     * @param name 中文名称。
     * @param description 算子用途。
     * @param capability 运行方式。
     * @param properties 字段规则。
     * @param required 必填字段。
     * @return 可登记的部署声明。
     */
    protected PluginDescriptor describe(
            String name,
            String description,
            PluginCapability capability,
            Map<String, Object> properties,
            String... required) {
        return new PluginDescriptor(
                id(),
                version(),
                name,
                description,
                PluginKind.OPERATOR,
                capability,
                Map.of(
                        "type",
                        "object",
                        "additionalProperties",
                        false,
                        "properties",
                        properties,
                        "required",
                        List.of(required)));
    }

    /**
     * 声明可选的简短字段名。
     *
     * @return 字段名约束。
     */
    protected Map<String, Object> field() {
        return Map.of("type", "string", "minLength", 1, "maxLength", 128);
    }

    /**
     * 声明有界整数参数。
     *
     * @param minimum 最小值。
     * @param maximum 最大值。
     * @return 整数约束。
     */
    protected Map<String, Object> integer(int minimum, int maximum) {
        return Map.of("type", "integer", "minimum", minimum, "maximum", maximum);
    }

    /**
     * 声明封闭字符串选项。
     *
     * @param choices 合法值。
     * @return 字符串枚举约束。
     */
    protected Map<String, Object> choice(String... choices) {
        return Map.of("type", "string", "enum", List.of(choices));
    }
}
