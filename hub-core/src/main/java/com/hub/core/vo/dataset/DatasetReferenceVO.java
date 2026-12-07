package com.hub.core.vo.dataset;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Data;

/** 目标项目拥有的只读版本引用。 */
@Data
public final class DatasetReferenceVO {

    /** 只读引用标识。 */
    private final String id;

    /** 源项目标识。 */
    private final String sourceProjectId;

    /** 源数据集标识。 */
    private final String sourceDatasetId;

    /** 审批固定的源版本。 */
    private final String sourceVersionId;

    /** 引用创建时间。 */
    private final OffsetDateTime createdAt;

    /**
     * 构建目标项目拥有的只读版本引用。
     *
     * @param id 只读引用标识。
     * @param sourceProjectId 源项目标识。
     * @param sourceDatasetId 源数据集标识。
     * @param sourceVersionId 审批固定的源版本。
     * @param createdAt 引用创建时间。
     */
    @Builder
    @JsonCreator
    public DatasetReferenceVO(
            @JsonProperty("id") String id,
            @JsonProperty("sourceProjectId") String sourceProjectId,
            @JsonProperty("sourceDatasetId") String sourceDatasetId,
            @JsonProperty("sourceVersionId") String sourceVersionId,
            @JsonProperty("createdAt") OffsetDateTime createdAt) {
        this.id = id;
        this.sourceProjectId = sourceProjectId;
        this.sourceDatasetId = sourceDatasetId;
        this.sourceVersionId = sourceVersionId;
        this.createdAt = createdAt;
    }
}
