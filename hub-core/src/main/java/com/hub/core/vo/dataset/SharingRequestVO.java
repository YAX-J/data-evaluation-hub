package com.hub.core.vo.dataset;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Data;

/** 可审计的数据集版本共享申请。 */
@Data
public final class SharingRequestVO {

    /** 申请标识。 */
    private final String id;

    /** 数据集标识。 */
    private final String datasetId;

    /** 待共享固定版本。 */
    private final String versionId;

    /** 申请 SHARED 或 PUBLIC。 */
    private final String targetVisibility;

    /** 申请时可见性。 */
    private final String expectedVisibility;

    /** PENDING、APPROVED 或 REJECTED。 */
    private final String status;

    /** 申请主体。 */
    private final String requestedBy;

    /** 申请依据。 */
    private final String reason;

    /** 申请时间。 */
    private final OffsetDateTime createdAt;

    /**
     * 构建可审计的数据集版本共享申请。
     *
     * @param id 申请标识。
     * @param datasetId 数据集标识。
     * @param versionId 待共享固定版本。
     * @param targetVisibility 申请 SHARED 或 PUBLIC。
     * @param expectedVisibility 申请时可见性。
     * @param status PENDING、APPROVED 或 REJECTED。
     * @param requestedBy 申请主体。
     * @param reason 申请依据。
     * @param createdAt 申请时间。
     */
    @Builder
    @JsonCreator
    public SharingRequestVO(
            @JsonProperty("id") String id,
            @JsonProperty("datasetId") String datasetId,
            @JsonProperty("versionId") String versionId,
            @JsonProperty("targetVisibility") String targetVisibility,
            @JsonProperty("expectedVisibility") String expectedVisibility,
            @JsonProperty("status") String status,
            @JsonProperty("requestedBy") String requestedBy,
            @JsonProperty("reason") String reason,
            @JsonProperty("createdAt") OffsetDateTime createdAt) {
        this.id = id;
        this.datasetId = datasetId;
        this.versionId = versionId;
        this.targetVisibility = targetVisibility;
        this.expectedVisibility = expectedVisibility;
        this.status = status;
        this.requestedBy = requestedBy;
        this.reason = reason;
        this.createdAt = createdAt;
    }
}
