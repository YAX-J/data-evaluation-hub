package com.hub.core.bo.dataset;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Data;

/** 训练扫描的固定已发布版本位置。 */
@Data
public final class LeakageVersion {

    /** 数据集标识。 */
    private final String datasetId;

    /** 不可变版本标识。 */
    private final String versionId;

    /** 版本指纹。 */
    private final String contentHash;

    /** 训练样本数。 */
    private final long sampleCount;

    /**
     * 构建训练扫描的固定已发布版本位置。
     *
     * @param datasetId 数据集标识。
     * @param versionId 不可变版本标识。
     * @param contentHash 版本指纹。
     * @param sampleCount 训练样本数。
     */
    @Builder
    @JsonCreator
    public LeakageVersion(
            @JsonProperty("datasetId") String datasetId,
            @JsonProperty("versionId") String versionId,
            @JsonProperty("contentHash") String contentHash,
            @JsonProperty("sampleCount") long sampleCount) {
        this.datasetId = datasetId;
        this.versionId = versionId;
        this.contentHash = contentHash;
        this.sampleCount = sampleCount;
    }
}
