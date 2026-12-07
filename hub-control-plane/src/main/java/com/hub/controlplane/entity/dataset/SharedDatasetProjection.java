package com.hub.controlplane.entity.dataset;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** SharedDatasetProjection 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SharedDatasetProjection {

    /** 当前项目拥有的数据集标识。 */
    private String datasetId;

    /** 项目隔离标识。 */
    private String projectId;

    /** 资产、分支或标签的显示名称。 */
    private String name;

    /** 面向用户的资产说明。 */
    private String description;

    /** 数据模态名称，与 PostgreSQL 字符串约束一致。 */
    private String modality;

    /** 当前项目中的固定版本标识。 */
    private String versionId;

    /** 业务指定的版本名称。 */
    private String version;

    /** 资产当前可见性，公开或跨项目共享仍需审批。 */
    private String visibility;

    /** 数据库记录的实际样本数量。 */
    private long sampleCount;
}
