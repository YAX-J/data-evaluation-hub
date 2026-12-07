package com.hub.core.vo.dataset;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Data;

/** 仅暴露批准版本的共享目录条目。 */
@Data
public final class SharedDatasetVO {

    /** 源数据集标识。 */
    private final String id;

    /** 源项目标识。 */
    private final String sourceProjectId;

    /** 资产名称。 */
    private final String name;

    /** 资产描述。 */
    private final String description;

    /** 数据模态。 */
    private final String modality;

    /** 批准的已发布版本。 */
    private final String versionId;

    /** 批准的版本名称。 */
    private final String version;

    /** 批准版本的样本数。 */
    private final long sampleCount;

    /** 当前共享范围。 */
    private final String visibility;

    /**
     * 构建仅暴露批准版本的共享目录条目。
     *
     * @param id 源数据集标识。
     * @param sourceProjectId 源项目标识。
     * @param name 资产名称。
     * @param description 资产描述。
     * @param modality 数据模态。
     * @param versionId 批准的已发布版本。
     * @param version 批准的版本名称。
     * @param sampleCount 批准版本的样本数。
     * @param visibility 当前共享范围。
     */
    @Builder
    @JsonCreator
    public SharedDatasetVO(
            @JsonProperty("id") String id,
            @JsonProperty("sourceProjectId") String sourceProjectId,
            @JsonProperty("name") String name,
            @JsonProperty("description") String description,
            @JsonProperty("modality") String modality,
            @JsonProperty("versionId") String versionId,
            @JsonProperty("version") String version,
            @JsonProperty("sampleCount") long sampleCount,
            @JsonProperty("visibility") String visibility) {
        this.id = id;
        this.sourceProjectId = sourceProjectId;
        this.name = name;
        this.description = description;
        this.modality = modality;
        this.versionId = versionId;
        this.version = version;
        this.sampleCount = sampleCount;
        this.visibility = visibility;
    }
}
