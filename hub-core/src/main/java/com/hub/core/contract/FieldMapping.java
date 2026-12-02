package com.hub.core.contract;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Set;
import lombok.Builder;
import lombok.Data;

/**
 * 单条字段映射声明，使用 JSON Pointer 描述来源路径，并约束标准目标和必填属性。
 */
@Data
public final class FieldMapping {

    /** 允许映射到的标准字段集合。 */
    private static final Set<String> TARGETS = Set.of("prompt", "reference", "context", "label");

    /** JSON Pointer 来源路径；空字符串表示整个载荷。 */
    @NotNull
    private final String sourcePath;

    /** 标准目标字段，仅允许 prompt、reference、context 或 label。 */
    @NotBlank
    @Pattern(regexp = "prompt|reference|context|label")
    private final String targetField;

    /** 执行映射时来源值是否必须存在且非空引用。 */
    private final boolean required;

    /**
     * 构建单条字段映射声明，检查字段约束并保护不可变性。
     *
     * @param sourcePath JSON Pointer 来源路径；空字符串表示整个载荷。
     * @param targetField 标准目标字段，仅允许 prompt、reference、context 或 label。
     * @param required 执行映射时来源值是否必须存在且非空引用。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public FieldMapping(@JsonProperty("sourcePath") String sourcePath,
                        @JsonProperty("targetField") String targetField,
                        @JsonProperty("required") boolean required) {
        if (sourcePath == null || (!sourcePath.isEmpty() && !sourcePath.startsWith("/"))) {
            throw invalid("sourcePath must be a JSON Pointer with valid ~0/~1 escapes");
        }
        // JSON Pointer 的转义符后只能跟 0 或 1，避免保存无法按约定解码的路径。
        for (int index = 0; index < sourcePath.length(); index++) {
            if (sourcePath.charAt(index) == '~') {
                if (++index == sourcePath.length()
                        || (sourcePath.charAt(index) != '0' && sourcePath.charAt(index) != '1')) {
                    throw invalid("sourcePath must be a JSON Pointer with valid ~0/~1 escapes");
                }
            }
        }
        if (!TARGETS.contains(targetField == null ? "" : targetField)) {
            throw invalid("targetField must be prompt, reference, context or label");
        }
        this.sourcePath = sourcePath;
        this.targetField = targetField;
        this.required = required;
    }

    /**
     * 创建不回显载荷正文的统一字段或结构校验异常。
     *
     * @param message 不包含敏感正文的可读异常消息。
     * @return 携带对应领域错误码的异常对象。
     */
    private static HubException invalid(String message) {
        return new HubException(ErrorCode.INVALID_FIELD_MAPPING, message);
    }
}
