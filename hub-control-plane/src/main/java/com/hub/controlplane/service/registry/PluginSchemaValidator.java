package com.hub.controlplane.service.registry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.registry.SchemaValidationVO;
import com.hub.core.vo.registry.SchemaViolationVO;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.resource.ClasspathSchemaLoader;
import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** 有大小和深度上限的离线 2020-12 校验，不加载外部资源。 */
@Service
public class PluginSchemaValidator {

    /** 内置 2020-12 元 Schema 地址，仅映射库内资源。 */
    private static final String META = "https://json-schema.org/draft/2020-12/schema";

    /** 独立映射器不修改应用全局配置。 */
    private final ObjectMapper json = new ObjectMapper();

    /** 严禁默认 URI 加载器回退。 */
    private final JsonSchemaFactory factory =
            JsonSchemaFactory.getInstance(
                    SpecVersion.VersionFlag.V202012,
                    builder ->
                            builder.schemaLoaders(
                                    loaders ->
                                            loaders.add(
                                                    iri -> {
                                                        if (!iri.toString()
                                                                .startsWith(
                                                                        "classpath:draft/2020-12/")) {
                                                            throw new IllegalArgumentException(
                                                                    "禁止外部 Schema");
                                                        }

                                                        var resource =
                                                                new ClasspathSchemaLoader()
                                                                        .getSchema(iri);

                                                        if (resource == null) {
                                                            throw new IllegalArgumentException(
                                                                    "内置 Schema 不存在");
                                                        }

                                                        return resource;
                                                    })));

    /**
     * 验证部署元信息中的配置契约。
     *
     * @param schema 配置 Schema。
     */
    public void requireSchema(Map<String, Object> schema) {
        try {
            JsonNode node = bounded(schema);
            inspect(node, 0);

            if (node.has("$schema") && !META.equals(node.get("$schema").asText())) {
                throw new IllegalArgumentException();
            }
            if (!factory.getSchema(SchemaLocation.of(META)).validate(node).isEmpty()) {
                throw new IllegalArgumentException();
            }
            factory.getSchema(node).initializeValidators();
        } catch (RuntimeException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "插件配置契约不符合离线 Schema 约束");
        }
    }

    /**
     * 校验实际配置，只返回路径和约束，不暴露值。
     *
     * @param schema 已校验契约。
     * @param parameters 输入参数。
     * @return 安全校验结果。
     */
    public SchemaValidationVO validate(Map<String, Object> schema, Map<String, Object> parameters) {
        requireSchema(schema);
        JsonNode value;

        try {
            value = bounded(parameters);
        } catch (RuntimeException exception) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "配置超过大小或深度限制");
        }

        try {
            var errors =
                    factory.getSchema(json.valueToTree(schema)).validate(value).stream()
                            .map(
                                    value2 ->
                                            new SchemaViolationVO(
                                                    value2.getInstanceLocation().toString(),
                                                    value2.getType()))
                            .sorted(
                                    Comparator.comparing(SchemaViolationVO::getPath)
                                            .thenComparing(SchemaViolationVO::getKeyword))
                            .limit(50)
                            .toList();
            return new SchemaValidationVO(errors.isEmpty(), errors);
        } catch (RuntimeException exception2) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "插件配置契约暂不可用");
        }
    }

    /**
     * 限制 JSON 数据大小及深度。
     *
     * @param value JSON 对象。
     * @return 有界树。
     */
    private JsonNode bounded(Map<String, Object> value) {
        try {
            if (value == null) {
                throw new IllegalArgumentException();
            }

            JsonNode node = json.valueToTree(value);
            depth(node, 0);

            if (json.writeValueAsBytes(node).length > 65536) {
                throw new IllegalArgumentException();
            }

            return node;
        } catch (IOException exception) {
            throw new IllegalArgumentException();
        }
    }

    /**
     * 限制嵌套，避免递归 Schema 及超深输入。
     *
     * @param node 当前节点。
     * @param level 当前深度。
     */
    private void depth(JsonNode node, int level) {
        if (level > 32) {
            throw new IllegalArgumentException();
        }
        if (node.isContainerNode()) {
            node.forEach(child -> depth(child, level + 1));
        }
    }

    /**
     * 本期拒绝所有引用及自定义元 Schema，避免递归或远程加载。
     *
     * @param node Schema 节点。
     * @param level 深度。
     */
    private void inspect(JsonNode node, int level) {
        if (level > 32) {
            throw new IllegalArgumentException();
        }
        if (node.isObject()) {
            for (String key :
                    List.of("$ref", "$dynamicRef", "$recursiveRef", "$id", "$vocabulary")) {
                if (node.has(key)) {
                    throw new IllegalArgumentException();
                }
            }
            if (node.has("$schema") && !META.equals(node.get("$schema").asText())) {
                throw new IllegalArgumentException();
            }
        }
        if (node.isContainerNode()) {
            node.forEach(child -> inspect(child, level + 1));
        }
    }
}
