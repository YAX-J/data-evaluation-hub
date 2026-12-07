package com.hub.pipeline.operator.privacy;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.dto.pipeline.PrivacyRedactionConfig;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.PluginCapability;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.pipeline.operator.BuiltinOperator;
import com.hub.pipeline.operator.OperatorValues;
import java.io.Serial;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 递归检查样本 JSON 与标签，产生可审核的脱敏草稿和非明文统计。 */
@Component
public class PrivacyRedactionOperator extends BuiltinOperator implements RowOperator {

    /** 序列化版本，部署密钥不会随算子序列化。 */
    @Serial
    private static final long serialVersionUID = 1L;

    /** 只在受控 Spring 容器中初始化的密钥服务。 */
    private final transient PrivacyCrypto crypto;

    /** ServiceLoader 环境可使用掩码或丢弃。 */
    public PrivacyRedactionOperator() {
        this(null);
    }

    /**
     * 注入服务端密钥管理，不通过节点参数接收密钥。
     *
     * @param crypto 加工服务本地加密器。
     */
    @Autowired
    public PrivacyRedactionOperator(PrivacyCrypto crypto) {
        this.crypto = crypto;
    }

    /** {@inheritDoc} */
    @Override
    public String id() {
        return "hub.privacy.redact";
    }

    /** {@inheritDoc} */
    @Override
    public PluginDescriptor descriptor() {
        return describe(
                "PII 检测与脱敏",
                "检测样本载荷、字段名和标签中的 PII，输出脱敏审核标记",
                PluginCapability.ROW,
                Map.of("strategy", choice("MASK", "HASH", "ENCRYPT", "DROP")));
    }

    /** {@inheritDoc} */
    @Override
    public List<DataSample> apply(DataSample sample, PipelineContext context) {
        var strategy = OperatorValues.config(context, PrivacyRedactionConfig.class).getStrategy();

        if (strategy.equals("HASH") || strategy.equals("ENCRYPT")) {
            if (crypto == null) {
                throw new HubException(
                        ErrorCode.INVALID_PAYLOAD, "PIPELINE_PRIVACY_CRYPTO_UNAVAILABLE");
            }
            crypto.requireKey();
        }
        // 标识及源血缘不可改写。存在命中时整行丢弃，避免从其他字段泄露原值。
        if (containsPlain(sample.getSampleId())
                || sample.getSourceLineage().stream().anyMatch(this::containsPlain)) {
            return List.of();
        }

        var audit = new Audit();
        var payload =
                map(sample.getPayload(), "payload", false, context.getProjectId(), strategy, audit);
        var tags = new ArrayList<String>();
        for (var tag : sample.getTags()) {
            if (!auditTag(tag)) {
                var checked = redact(tag, "tags", false, context.getProjectId(), strategy, audit);

                if (!checked.isBlank()) {
                    tags.add(checked);
                }
            }
        }
        if (audit.collision || strategy.equals("DROP") && audit.rawCount > 0) {
            return List.of();
        }
        tags.add("piiChecked=true");
        tags.add("redactedCount=" + audit.count);
        tags.add("redactedTypes=" + String.join(",", audit.types));
        tags.add("redactedFields=" + String.join(",", audit.fields.stream().limit(32).toList()));

        return List.of(OperatorValues.copy(sample, payload, tags));
    }

    /**
     * 审查对象键和值，冲突时丢弃整行而不覆盖字段。
     *
     * @param input 当前对象。
     * @param path 安全审计字段。
     * @param forced 上游名称是否声明秘密。
     * @param projectId 当前项目。
     * @param strategy 替换策略。
     * @param audit 本行计数。
     * @return 新对象。
     */
    private Map<String, Object> map(
            Map<?, ?> input,
            String path,
            boolean forced,
            String projectId,
            String strategy,
            Audit audit) {
        var output = new LinkedHashMap<String, Object>();
        for (var entry : input.entrySet()) {
            var original = (String) entry.getKey();
            var key = redact(original, "payload.keys", false, projectId, strategy, audit);
            var field = path;

            if (path.equals("payload")) {
                field =
                        key.matches("[A-Za-z_][A-Za-z0-9_-]{0,63}")
                                ? "payload." + key
                                : "payload.*";
            }
            if (output.containsKey(key)) {
                audit.collision = true;
            }
            output.put(
                    key,
                    value(
                            entry.getValue(),
                            field,
                            forced
                                    || PrivacyRules.secretField(
                                            PrivacyRules.detectionText(original)),
                            projectId,
                            strategy,
                            audit));
        }

        return output;
    }

    /**
     * 检查任意深度内的 JSON 值，数字敏感值替换为字符串标记。
     *
     * @param input 当前值。
     * @param path 不含原始敏感值的字段标记。
     * @param forced 是否整值处理。
     * @param projectId 当前项目。
     * @param strategy 替换策略。
     * @param audit 本行计数。
     * @return 处理后的 JSON 值。
     */
    private Object value(
            Object input,
            String path,
            boolean forced,
            String projectId,
            String strategy,
            Audit audit) {
        if (input instanceof Map<?, ?> object) {
            return map(object, path, forced, projectId, strategy, audit);
        }
        if (input instanceof List<?> array) {
            return array.stream()
                    .map(element -> value(element, path, forced, projectId, strategy, audit))
                    .toList();
        }
        if (input instanceof String || input instanceof Number) {
            String text = input.toString();

            if (input instanceof BigDecimal decimal
                    && decimal.scale() <= 0
                    && (long) decimal.precision() - decimal.scale() <= 64) {
                // 已有版本的整数可能以指数表示，恢复数字后才能检查电话或卡号。
                text = decimal.toPlainString();
            }

            String checked = redact(text, path, forced, projectId, strategy, audit);

            return text.equals(checked) ? input : checked;
        }

        return input;
    }

    /**
     * 检测并替换文本，把已经替换的占位符纳入稳定审计计数。
     *
     * @param text 原始文本。
     * @param path 安全字段标记。
     * @param forced 是否整值处理。
     * @param projectId 当前项目。
     * @param strategy 替换策略。
     * @param audit 本行计数。
     * @return 脱敏文本或无命中的原文。
     */
    private String redact(
            String text,
            String path,
            boolean forced,
            String projectId,
            String strategy,
            Audit audit) {
        if (text.length() > 1048576) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_PRIVACY_TEXT_LIMIT");
        }
        if (forced && !text.isBlank() && !PrivacyRules.masked(text)) {
            audit.add(path, "API_KEY", true);
            return replacement(projectId, "API_KEY", text, strategy);
        }

        var detection = PrivacyRules.detectionText(text);
        var hits = PrivacyRules.hits(detection);
        var result = new StringBuilder();
        int offset = 0;
        boolean changed = false;
        for (var hit : hits) {
            var original = detection.substring(hit.getStart(), hit.getEnd());
            audit.add(path, hit.getType(), !hit.isMarker());
            result.append(detection, offset, hit.getStart());
            result.append(
                    hit.isMarker()
                            ? original
                            : replacement(projectId, hit.getType(), original, strategy));
            changed |= !hit.isMarker();
            offset = hit.getEnd();
        }

        return changed ? result.append(detection, offset, detection.length()).toString() : text;
    }

    /**
     * 生成统一掩码或项目隔离的伪匿名标记。
     *
     * @param projectId 当前项目。
     * @param type 检测规则。
     * @param original 原值。
     * @param strategy 替换策略。
     * @return 可作为 JSON 字符串使用的安全标记。
     */
    private String replacement(
            String projectId,
            String type,
            String original,
            String strategy) {
        return switch (strategy) {
            case "HASH", "ENCRYPT" ->
                    "["
                            + type
                            + ":"
                            + crypto.protect(projectId, type, original, strategy.equals("ENCRYPT"))
                            + "]";
            case "MASK", "DROP" -> "[" + type + "]";
            default ->
                    throw new HubException(
                            ErrorCode.INVALID_PAYLOAD, "PIPELINE_PRIVACY_INVALID_STRATEGY");
        };
    }

    /**
     * 检测不得改写的结构字段中是否仍有原始敏感值。
     *
     * @param text 标识或血缘。
     * @return 是否命中原始信息。
     */
    private boolean containsPlain(String text) {
        return PrivacyRules.hits(PrivacyRules.detectionText(text)).stream()
                .anyMatch(hit -> !hit.isMarker());
    }

    /**
     * 忽略旧的审计标签并根据当前输出重新生成。
     *
     * @param value 当前标签。
     * @return 是否是保留审计标签。
     */
    private boolean auditTag(String value) {
        return value.startsWith("piiChecked=")
                || value.startsWith("redactedCount=")
                || value.startsWith("redactedTypes=")
                || value.startsWith("redactedFields=");
    }

    /** 单行计数，只保存固定类别和有界字段名以供人工审核。 */
    private static final class Audit {

        /** 替换及安全占位符总数。 */
        private int count;

        /** 当前仍命中的原始片段数。 */
        private int rawCount;

        /** 对象键改写是否产生冲突。 */
        private boolean collision;

        /** 去重后的类别。 */
        private final TreeSet<String> types = new TreeSet<>();

        /** 去重后的字段名。 */
        private final TreeSet<String> fields = new TreeSet<>();

        /**
         * 计入一处脱敏或安全标记。
         *
         * @param field 安全字段。
         * @param type 固定类型。
         * @param raw 是否为本次查出的原始片段。
         */
        private void add(
                String field,
                String type,
                boolean raw) {
            count++;

            if (raw) {
                rawCount++;
            }
            types.add(type);
            fields.add(field);
        }
    }
}
