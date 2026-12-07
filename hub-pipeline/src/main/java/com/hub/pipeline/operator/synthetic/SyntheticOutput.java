package com.hub.pipeline.operator.synthetic;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.contract.DataContract;
import com.hub.core.contract.FieldMapping;
import com.hub.core.dto.pipeline.SyntheticOperatorConfig;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.pipeline.contract.DataContractService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 严格验证模型结果，只允许定义的字段，禁止模型写入平台元数据。 */
final class SyntheticOutput {

    /** 仅剥除包裹整个响应的单个代码围栏，JSON 内容仍严格校验。 */
    private static final Pattern JSON_FENCE =
            Pattern.compile("(?is)\\A```(?:json)?[ \\t]*\\R(.*?)\\R```[ \\t]*\\z");

    /** 单次响应解析器，拒绝重复键及尾随正文。 */
    private static final ObjectMapper JSON =
            new ObjectMapper()
                    .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /** RAG 默认契约，要求问句、标准答案及可追溯上下文。 */
    private static final DataContract QA =
            new DataContract(
                    "synthetic-rag",
                    "1",
                    List.of(
                            mapping("prompt", true),
                            mapping("reference", true),
                            mapping("context", true)));

    /** 普通生成任务允许模型提供标准答案。 */
    private static final DataContract TEXT =
            new DataContract(
                    "synthetic-text",
                    "1",
                    List.of(mapping("prompt", true), mapping("reference", false)));

    /** 数据契约验证器，无业务共享状态。 */
    private final DataContractService contracts = new DataContractService();

    /**
     * 给支持结构化输出的部署提供同一响应约束，服务端仍独立复核。
     *
     * @param kind 当前任务模式。
     * @param config 冻结配置。
     * @return 当前调用的响应 Schema。
     */
    Map<String, Object> schema(SyntheticKind kind, SyntheticOperatorConfig config) {
        var text = Map.of("type", "string", "minLength", 1, "maxLength", 4096);
        Map<String, ?> properties;
        List<String> required;
        int count = config.getCount();

        if (kind == SyntheticKind.ANNOTATION) {
            count = 1;
            properties =
                    Map.of(
                            "label",
                            Map.of("type", "string", "enum", config.getLabels()),
                            "confidence",
                            Map.of("type", "integer", "minimum", 0, "maximum", 100));
            required = List.of("label", "confidence");
        } else if (kind == SyntheticKind.RAG) {
            properties = Map.of("prompt", text, "reference", text);
            required = List.of("prompt", "reference");
        } else {
            properties = Map.of("prompt", text, "reference", text);
            required = List.of("prompt");
        }

        var item =
                Map.<String, Object>of(
                        "type",
                        "object",
                        "required",
                        required,
                        "additionalProperties",
                        false,
                        "properties",
                        properties);

        if (kind == SyntheticKind.RAG && count == 1) {
            return item;
        }

        return Map.of(
                "type",
                "object",
                "required",
                List.of("items"),
                "additionalProperties",
                false,
                "properties",
                Map.of(
                        "items",
                        Map.of(
                                "type",
                                "array",
                                "minItems",
                                count,
                                "maxItems",
                                count,
                                "items",
                                item)));
    }

    /**
     * 解析期望的精确条数，校验标签、证据与目标契约。
     *
     * @param raw 模型返回内容。
     * @param kind 算子模式。
     * @param config 本节点冻结配置。
     * @param seed 当前输入。
     * @param chunks 当前输入的独立证据片段。
     * @return 已验证的原始对象列表。
     */
    List<Map<String, Object>> parse(
            String raw,
            SyntheticKind kind,
            SyntheticOperatorConfig config,
            String seed,
            List<String> chunks) {
        if (raw.length() > 32768) {
            throw malformed();
        }

        try {
            String body = raw.strip();
            var fence = JSON_FENCE.matcher(body);

            if (fence.matches()) {
                body = fence.group(1);
            }

            var tree = JSON.readTree(body);

            if (tree != null && kind == SyntheticKind.RAG && config.getCount() == 1) {
                return List.of(generate(tree, kind, config, chunks));
            }

            var items = tree == null ? null : tree.get("items");
            int expected = kind == SyntheticKind.ANNOTATION ? 1 : config.getCount();

            if (tree == null
                    || !tree.isObject()
                    || tree.size() != 1
                    || items == null
                    || !items.isArray()
                    || items.size() != expected) {
                throw malformed();
            }

            var output = new ArrayList<Map<String, Object>>();
            var prompts = new HashSet<String>();
            for (var item : items) {
                var row =
                        kind == SyntheticKind.ANNOTATION
                                ? annotation(item, seed, config)
                                : generate(item, kind, config, chunks);

                if (kind != SyntheticKind.ANNOTATION
                        && (!prompts.add(row.get("prompt").toString())
                                || row.get("prompt").equals(seed))) {
                    throw malformed();
                }
                output.add(row);
            }

            return List.copyOf(output);
        } catch (IOException exception) {
            throw malformed();
        }
    }

    /**
     * 提取纯数据生成结果并核对文档证据。
     *
     * @param item 模型输出对象。
     * @param kind 合成模式。
     * @param config 节点参数。
     * @param chunks 授权文档切片。
     * @return 经过平台字段约束的载荷。
     */
    private Map<String, Object> generate(
            JsonNode item,
            SyntheticKind kind,
            SyntheticOperatorConfig config,
            List<String> chunks) {
        fields(item, Set.of("prompt", "reference"));
        var output = new LinkedHashMap<String, Object>();
        String prompt = text(item.get("prompt"), 4096);
        output.put("prompt", prompt);

        if (item.has("reference") || kind == SyntheticKind.RAG) {
            output.put("reference", text(item.get("reference"), 4096));
        }
        if (kind == SyntheticKind.RAG) {
            if (chunks.size() != config.getHops()
                    || !(prompt.endsWith("?") || prompt.endsWith("？"))) {
                throw malformed();
            }
            output.put("context", String.join("\n", chunks));
        }
        validateContract(output, kind, config);

        return output;
    }

    /**
     * 只接受声明标签和 0 到 100 的整数置信度，低置信保留候选给人审核。
     *
     * @param item 模型输出对象。
     * @param seed 原文。
     * @param config 节点配置。
     * @return 带置信路由的载荷。
     */
    private Map<String, Object> annotation(
            JsonNode item,
            String seed,
            SyntheticOperatorConfig config) {
        fields(item, Set.of("label", "confidence"));
        String label = text(item.get("label"), 80);
        var confidence = item.get("confidence");

        if (!config.getLabels().contains(label)
                || confidence == null
                || !confidence.isIntegralNumber()
                || !confidence.canConvertToInt()
                || confidence.intValue() < 0
                || confidence.intValue() > 100) {
            throw malformed();
        }

        var output = new LinkedHashMap<String, Object>();
        boolean accepted = confidence.intValue() >= config.getConfidencePercent();
        output.put("prompt", seed);
        output.put(accepted ? "label" : "suggestedLabel", label);
        output.put("labelConfidencePercent", confidence.intValue());
        output.put("annotationStatus", accepted ? "ACCEPTED" : "NEEDS_REVIEW");
        validateContract(output, SyntheticKind.ANNOTATION, config);

        return output;
    }

    /**
     * 使用现有 DataContract 实现检验每行，同时约束标准输出的文本类型。
     *
     * @param output 当前输出。
     * @param kind 算子模式。
     * @param config 冻结配置。
     */
    private void validateContract(
            Map<String, Object> output,
            SyntheticKind kind,
            SyntheticOperatorConfig config) {
        try {
            contracts.extract(kind == SyntheticKind.RAG ? QA : TEXT, output);

            if (config.getOutputContract() != null) {
                var projected = contracts.extract(config.getOutputContract(), output);

                if (projected.isEmpty()
                        || projected.values().stream()
                                .anyMatch(
                                        value ->
                                                !(value instanceof String text)
                                                        || text.isBlank())) {
                    throw malformed();
                }
            }
        } catch (HubException exception) {
            throw malformed();
        }
    }

    /**
     * 检查仅有允许的字段。
     *
     * @param item 原对象。
     * @param allowed 白名单字段。
     */
    private void fields(JsonNode item, Set<String> allowed) {
        if (!item.isObject()) {
            throw malformed();
        }

        var names = item.fieldNames();
        while (names.hasNext()) {
            if (!allowed.contains(names.next())) {
                throw malformed();
            }
        }
    }

    /**
     * 验证有界、非空的纯文本。
     *
     * @param node 原值。
     * @param max 字符上限。
     * @return 去首尾空白的文本。
     */
    private String text(JsonNode node, int max) {
        if (node == null
                || !node.isTextual()
                || node.textValue().isBlank()
                || node.textValue().length() > max
                || node.textValue().indexOf('\0') >= 0) {
            throw malformed();
        }
        return node.textValue().strip();
    }

    /**
     * 声明标准字段到自身的映射。
     *
     * @param name 标准字段。
     * @param required 是否必填。
     * @return 声明式映射。
     */
    private static FieldMapping mapping(String name, boolean required) {
        return new FieldMapping("/" + name, name, required);
    }

    /**
     * 返回不带模型正文的固定错误码。
     *
     * @return 输出结构错误。
     */
    private HubException malformed() {
        return new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_MODEL_OUTPUT_INVALID");
    }
}
