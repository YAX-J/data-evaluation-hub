package com.hub.core.vo.dataset;

import com.hub.core.enums.Modality;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 项目内的数据集元数据，不含对象存储凭证。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatasetVO {

    /** 数据集标识。 */
    private String id;

    /** 名称。 */
    private String name;

    /** 说明。 */
    private String description;

    /** 模态。 */
    private Modality modality;

    /** 资产可见性。 */
    private String visibility;

    /** 最近版本名称，可为空。 */
    private String latestVersion;

    /** 最近版本的样本数。 */
    private long sampleCount;

    /** 最近变更时间。 */
    private OffsetDateTime updatedAt;
}
