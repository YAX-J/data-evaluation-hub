package com.hub.controlplane.entity.dataset;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** LeakageTrainingProjection 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LeakageTrainingProjection {

    /** 当前项目拥有的数据集标识。 */
    private String datasetId;

    /** 当前项目中的固定版本标识。 */
    private String versionId;

    /** 不可变样本或版本的规范化内容摘要。 */
    private String contentHash;

    /** 数据库记录的实际样本数量。 */
    private long sampleCount;
}
