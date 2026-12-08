package com.hub.controlplane.converter.dataset;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.core.contract.DataContract;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/** 导入载荷的有界转换与字段映射，所有业务执行留在控制面。 */
@Component
public class DatasetSampleConverter {

    /** 解析原始数据的独立映射器，不改变认证和其他业务接口的全局配置。 */
    private final ObjectMapper json =
            new ObjectMapper(
                            JsonFactory.builder()
                                    .streamReadConstraints(
                                            StreamReadConstraints.builder()
                                                    .maxNestingDepth(32)
                                                    .maxStringLength(1048576)
                                                    .maxNumberLength(1000)
                                                    .build())
                                    .build())
                    .enable(
                            DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                            DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    /**
     * 读取一条有界 JSON 对象。
     *
     * @param line 不超过一 MiB 的输入行。
     * @return 真实字段对象。
     */
    public Map<String, Object> parse(String line) {
        try {
            if (line.length() > 1048576) {
                throw new IllegalArgumentException();
            }

            var value = json.readValue(line, new TypeReference<Map<String, Object>>() {});

            if (value == null) {
                throw new IllegalArgumentException();
            }

            return value;
        } catch (Exception exception) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "IMPORT_INVALID_JSON");
        }
    }

    /**
     * 执行输入字段到标准字段的映射并验证元数据。
     *
     * @param raw 输入对象。
     * @param options 导入选项。
     * @param modality 数据集模态。
     * @param ordinal 稳定行位置。
     * @return 有界标准样本。
     */
    public DatasetSampleVO convert(
            Map<String, Object> raw,
            DatasetImportRequest options,
            Modality modality,
            long ordinal) {
        return convert(raw, options, modality, ordinal, false);
    }

    /**
     * 读取控制面已授权的规范对象分片，保留系统脱敏审计标签供结果核验。
     *
     * @param raw 存储对象的规范字段。
     * @param options 已固定输入配置。
     * @param modality 数据集模态。
     * @param ordinal 稳定行位置。
     * @return 标准样本。
     */
    public DatasetSampleVO convertStored(
            Map<String, Object> raw, DatasetImportRequest options, Modality modality, long ordinal) {
        return convert(raw, options, modality, ordinal, true);
    }

    /**
     * 规范化样本并按照输入来源保留或清除系统标签。
     *
     * @param raw 输入字段。
     * @param options 导入配置。
     * @param modality 数据集模态。
     * @param ordinal 稳定行位置。
     * @param stored 是否读取受控系统分片。
     * @return 已校验标准样本。
     */
    private DatasetSampleVO convert(
            Map<String, Object> raw, DatasetImportRequest options, Modality modality, long ordinal, boolean stored) {
        try {
            var tree = json.valueToTree(raw);

            if (!tree.isObject()) {
                throw new IllegalArgumentException();
            }

            var idNode = tree.hasNonNull("sampleId") ? tree.get("sampleId") : tree.get("id");
            var id = idNode == null ? "row-" + ordinal : idNode.asText();

            if (id.isBlank() || id.length() > 128) {
                throw new IllegalArgumentException();
            }

            var split =
                    tree.hasNonNull("split")
                            ? DataSplit.valueOf(tree.get("split").asText())
                            : options.getSplit();

            if (tree.has("tags")) {
                if (!tree.get("tags").isArray()) {
                    throw new IllegalArgumentException();
                }
                for (var tag : tree.get("tags")) {
                    if (!tag.isTextual()) {
                        throw new IllegalArgumentException();
                    }
                }
            }

            var rawTags =
                    tree.has("tags")
                            ? json.convertValue(
                                    tree.get("tags"), new TypeReference<List<String>>() {})
                            : List.<String>of();

            if (rawTags == null || rawTags.stream().anyMatch(tag -> tag == null || tag.isBlank())) {
                throw new IllegalArgumentException();
            }
            var tags = stored ? List.copyOf(rawTags) : rawTags.stream().filter(tag -> !reservedPrivacyTag(tag)).toList();
            if (tags.size() != rawTags.size()) {
                ((ObjectNode) tree).replace("tags", json.valueToTree(tags));
            }

            JsonNode payload = tree.path("payload").isObject() ? tree.get("payload") : tree;

            if (options.getContract() != null) {
                payload = mapped(payload, options.getContract());
            }

            var normalized = canonical(payload, 0);

            if (json.writeValueAsBytes(normalized).length > 1048576) {
                throw new IllegalArgumentException();
            }

            return new DatasetSampleVO(
                    id,
                    modality,
                    split,
                    json.convertValue(normalized, new TypeReference<Map<String, Object>>() {}),
                    tags);
        } catch (HubException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "IMPORT_INVALID_SAMPLE");
        }
    }

    /**
     * 标识只有平台脱敏执行器能生成的样本审计标签。
     *
     * @param tag 已校验标签。
     * @return 系统保留前缀命中时为真。
     */
    private boolean reservedPrivacyTag(String tag) {
        return tag.startsWith("piiChecked=") || tag.startsWith("redactedCount=")
                || tag.startsWith("redactedTypes=") || tag.startsWith("redactedFields=");
    }

    /**
     * 生成确定性载荷摘要；分区和标签也是样本内容的一部分。
     *
     * @param sample 标准样本。
     * @return 内容指纹。
     */
    public String fingerprint(DatasetSampleVO sample) {
        return TaskRules.digest(
                encode(
                        Map.of(
                                "payload",
                                sample.getPayload(),
                                "tags",
                                sample.getTags(),
                                "split",
                                sample.getSplit().name(),
                                "modality",
                                sample.getModality().name())));
    }

    /**
     * 输出确定性数据 JSON，不对原始样本应用任务凭证字段限制。
     *
     * @param value 受约束对象。
     * @return JSON 文本。
     */
    public String encode(Object value) {
        try {
            return json.writeValueAsString(canonical(json.valueToTree(value), 0));
        } catch (Exception exception) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "IMPORT_INVALID_SAMPLE");
        }
    }

    /**
     * 恢复持久化的导入选项。
     *
     * @param value 受控任务元数据中的选项。
     * @return 原始选项。
     */
    public DatasetImportRequest options(Object value) {
        return json.convertValue(value, DatasetImportRequest.class);
    }

    /**
     * 解析可选字段映射，拒绝过大声明。
     *
     * @param value JSON 声明或空。
     * @return 不可变数据契约或空。
     */
    public DataContract contract(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        try {
            if (value.length() > 65536) {
                throw new IllegalArgumentException();
            }
            return json.readValue(value, DataContract.class);
        } catch (Exception exception) {
            throw new HubException(ErrorCode.INVALID_FIELD_MAPPING, "字段映射声明不合法");
        }
    }

    /**
     * 按 JSON Pointer 提取标准字段，重复目标和必填缺失均拒绝。
     *
     * @param payload 输入载荷。
     * @param contract 不可变映射契约。
     * @return 映射后的对象。
     */
    private JsonNode mapped(JsonNode payload, DataContract contract) {
        var result = JsonNodeFactory.instance.objectNode();
        var targets = new HashSet<String>();
        for (var mapping : contract.getFieldMappings()) {
            if (!targets.add(mapping.getTargetField())) {
                throw new HubException(ErrorCode.INVALID_FIELD_MAPPING, "IMPORT_DUPLICATE_MAPPING");
            }

            var value = payload.at(mapping.getSourcePath());

            if (mapping.isRequired()
                    && (value.isMissingNode()
                            || value.isNull()
                            || (value.isTextual() && value.asText().isBlank()))) {
                throw new HubException(ErrorCode.REQUIRED_FIELD_MISSING, "IMPORT_REQUIRED_FIELD");
            }
            if (!value.isMissingNode()) {
                result.set(mapping.getTargetField(), value);
            }
        }

        return result;
    }

    /**
     * 递归排序对象并规范化数值，限制解析后的嵌套。
     *
     * @param value 当前节点。
     * @param depth 深度。
     * @return 有界规范化树。
     */
    private JsonNode canonical(JsonNode value, int depth) {
        if (depth > 32) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "IMPORT_NESTING_LIMIT");
        }
        if (value.isNumber()) {
            return JsonNodeFactory.instance.numberNode(value.decimalValue().stripTrailingZeros());
        }
        if (value.isObject()) {
            var values = new TreeMap<String, JsonNode>();
            value.fields()
                    .forEachRemaining(
                            entry ->
                                    values.put(
                                            entry.getKey(),
                                            canonical(entry.getValue(), depth + 1)));
            var result = JsonNodeFactory.instance.objectNode();
            values.forEach(result::set);

            return result;
        }
        if (value.isArray()) {
            var result = JsonNodeFactory.instance.arrayNode();
            value.forEach(child -> result.add(canonical(child, depth + 1)));

            return result;
        }

        return value;
    }
}
