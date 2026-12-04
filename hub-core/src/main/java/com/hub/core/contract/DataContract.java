package com.hub.core.contract;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.util.ContractChecks;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import lombok.Builder;
import lombok.Data;

/** 声明不同业务字段到标准评测字段的映射契约，仅保存规则而不执行提取。 */
@Data
public final class DataContract {

    /** 字段映射契约的名称。 */
    @NotBlank
    private final String name;

    /** 用于复现的版本名称。 */
    @NotBlank
    private final String version;

    /** 按声明顺序保存的映射规则，执行与重复目标检查由映射服务负责。 */
    @NotEmpty
    @Valid
    private final List<@NotNull FieldMapping> fieldMappings;

    /**
     * 构建不可变字段映射契约，检查名称、版本及规则列表的字段约束。
     *
     * @param name 字段映射契约的名称。
     * @param version 用于复现的版本名称。
     * @param fieldMappings 按声明顺序保存的映射规则，执行与重复目标检查由映射服务负责。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public DataContract(
            @JsonProperty("name") String name,
            @JsonProperty("version") String version,
            @JsonProperty("fieldMappings") List<FieldMapping> fieldMappings) {
        this.name = ContractChecks.text(name, "name");
        this.version = ContractChecks.text(version, "version");
        ContractChecks.required(fieldMappings, "fieldMappings");

        if (fieldMappings.isEmpty()) {
            throw new HubException(
                    ErrorCode.INVALID_FIELD_MAPPING, "At least one field mapping is required");
        }
        for (FieldMapping mapping : fieldMappings) {
            ContractChecks.required(mapping, "fieldMapping");
        }
        this.fieldMappings = List.copyOf(fieldMappings);
    }
}
