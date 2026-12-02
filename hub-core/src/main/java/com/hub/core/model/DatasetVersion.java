package com.hub.core.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.util.List;
import lombok.Builder;
import lombok.Data;

/**
 * 数据集不可变版本的元数据模型；发布、父版本关系和存储地址规则由控制面校验。
 */
@Data
public final class DatasetVersion {

    /** 数据集版本快照的唯一标识。 */
    @NotBlank
    private final String versionId;

    /** 所属项目标识，归属和权限由业务服务校验。 */
    @NotBlank
    private final String projectId;

    /** 版本所属的数据集标识。 */
    @NotBlank
    private final String datasetId;

    /** 用于复现的版本名称。 */
    @NotBlank
    private final String version;

    /** 内容的 SHA-256 小写十六进制指纹，模型仅检查格式。 */
    @NotBlank
    @Pattern(regexp = "[0-9a-f]{64}")
    private final String contentHash;

    /** 数据分片或清单的存储位置，地址规则和授权由业务服务检查。 */
    @NotNull
    private final URI storageUri;

    /** 描述数据结构的 JSON Schema 文本。 */
    @NotBlank
    private final String schemaJson;

    /** 来源父版本标识列表，引用关系由控制面校验。 */
    @NotNull
    private final List<@NotBlank String> parentVersionIds;

    /**
     * 构建数据集不可变版本的元数据模型，检查字段约束并保护不可变性。
     *
     * @param versionId 数据集版本快照的唯一标识。
     * @param projectId 所属项目标识，归属和权限由业务服务校验。
     * @param datasetId 版本所属的数据集标识。
     * @param version 用于复现的版本名称。
     * @param contentHash 内容的 SHA-256 小写十六进制指纹，模型仅检查格式。
     * @param storageUri 数据分片或清单的存储位置，地址规则和授权由业务服务检查。
     * @param schemaJson 描述数据结构的 JSON Schema 文本。
     * @param parentVersionIds 来源父版本标识列表，引用关系由控制面校验。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public DatasetVersion(@JsonProperty("versionId") String versionId,
                          @JsonProperty("projectId") String projectId,
                          @JsonProperty("datasetId") String datasetId,
                          @JsonProperty("version") String version,
                          @JsonProperty("contentHash") String contentHash,
                          @JsonProperty("storageUri") URI storageUri,
                          @JsonProperty("schemaJson") String schemaJson,
                          @JsonProperty("parentVersionIds") List<String> parentVersionIds) {
        this.versionId = ContractChecks.text(versionId, "versionId");
        this.projectId = ContractChecks.text(projectId, "projectId");
        this.datasetId = ContractChecks.text(datasetId, "datasetId");
        this.version = ContractChecks.text(version, "version");
        this.contentHash = ContractChecks.hash(contentHash);
        this.storageUri = ContractChecks.required(storageUri, "storageUri");
        this.schemaJson = ContractChecks.text(schemaJson, "schemaJson");
        this.parentVersionIds = ContractChecks.strings(parentVersionIds, "parentVersionIds");
    }
}
