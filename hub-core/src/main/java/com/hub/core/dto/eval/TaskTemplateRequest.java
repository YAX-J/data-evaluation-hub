package com.hub.core.dto.eval;

import com.hub.core.enums.AnswerExtractor;
import com.hub.core.enums.SutCapability;
import java.util.Set;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 创建自定义模板版本。 */
@Data
public class TaskTemplateRequest {

    /** 项目内模板名。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,64}")
    private String templateId;

    /** 模板版本。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_.+-]{1,64}")
    private String version;

    /** 仅允许双花括号变量的模板。 */
    @NotBlank
    @Size(max = 8192)
    private String prompt;

    /** 可渲染的顶层字段。 */
    @NotNull
    @Size(max = 32)
    private Set<String> variables;

    /** 仅裁判可见的字段。 */
    @NotNull
    @Size(max = 64)
    private Set<String> privateFields;

    /** 答案提取器。 */
    @NotNull
    private AnswerExtractor extractor;

    /** 正则或路径。 */
    @Size(max = 512)
    private String expression;

    /** 来源。 */
    @NotBlank
    @Size(max = 512)
    private String source;

    /** 许可证。 */
    @NotBlank
    @Size(max = 128)
    private String license;

    /** 来源内容 SHA-256。 */
    @NotBlank
    @Pattern(regexp = "[0-9a-f]{64}")
    private String checksum;

    /** 推理能力要求。 */
    @NotNull
    private Set<SutCapability> requiredCapabilities;
}
