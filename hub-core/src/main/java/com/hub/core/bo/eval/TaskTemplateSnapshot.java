package com.hub.core.bo.eval;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.AnswerExtractor;
import com.hub.core.enums.SutCapability;
import java.util.Set;
import java.util.Objects;
import lombok.Builder;
import lombok.Data;

/** 版本化模板的不可变内容，套件运行时只读取此快照。 */
@Data
public final class TaskTemplateSnapshot {

    /** 项目内模板名。 */
    private final String templateId;

    /** 模板版本。 */
    private final String version;

    /** 仅允许双花括号变量的模板。 */
    private final String prompt;

    /** 可渲染的顶层字段。 */
    private final Set<String> variables;

    /** 仅裁判可见的字段。 */
    private final Set<String> privateFields;

    /** 答案提取器。 */
    private final AnswerExtractor extractor;

    /** 正则或路径。 */
    private final String expression;

    /** 来源。 */
    private final String source;

    /** 许可证。 */
    private final String license;

    /** 来源内容 SHA-256。 */
    private final String checksum;

    /** 推理能力要求。 */
    private final Set<SutCapability> requiredCapabilities;

    /**
     * 冻结模板字段，拒绝空集合引用及可变别名。
     *
     * @param templateId 项目内模板名。
     * @param version 模板版本。
     * @param prompt 仅允许双花括号变量的模板。
     * @param variables 可渲染的顶层字段。
     * @param privateFields 仅裁判可见的字段。
     * @param extractor 答案提取器。
     * @param expression 正则或路径。
     * @param source 来源。
     * @param license 许可证。
     * @param checksum 来源内容 SHA-256。
     * @param requiredCapabilities 推理能力要求。
     */
    @JsonCreator
    @Builder
    public TaskTemplateSnapshot(
            @JsonProperty("templateId") String templateId,
            @JsonProperty("version") String version,
            @JsonProperty("prompt") String prompt,
            @JsonProperty("variables") Set<String> variables,
            @JsonProperty("privateFields") Set<String> privateFields,
            @JsonProperty("extractor") AnswerExtractor extractor,
            @JsonProperty("expression") String expression,
            @JsonProperty("source") String source,
            @JsonProperty("license") String license,
            @JsonProperty("checksum") String checksum,
            @JsonProperty("requiredCapabilities") Set<SutCapability> requiredCapabilities) {
        this.templateId = Objects.requireNonNull(templateId);
        this.version = Objects.requireNonNull(version);
        this.prompt = Objects.requireNonNull(prompt);
        this.variables = Set.copyOf(variables);
        this.privateFields = Set.copyOf(privateFields);
        this.extractor = Objects.requireNonNull(extractor);
        this.expression = expression;
        this.source = Objects.requireNonNull(source);
        this.license = Objects.requireNonNull(license);
        this.checksum = Objects.requireNonNull(checksum);
        this.requiredCapabilities = Set.copyOf(requiredCapabilities);
    }
}
