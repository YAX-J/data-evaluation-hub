package com.hub.controlplane.entity.dataset;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** LineageEntity 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "lineage_edges", autoResultMap = true)
public class LineageEntity {

    /** 业务生成的标识。 */
    @TableId(value = "edge_id", type = IdType.INPUT)
    private String id;

    /** 项目隔离标识。 */
    private String projectId;

    /** 同项目血缘的父版本标识。 */
    private String parentVersionId;

    /** 同项目血缘的子版本标识。 */
    private String childVersionId;

    /** 产生血缘边的算子及固定版本。 */
    private String operatorVersion;

    /** 产生当前血缘边的真实任务标识。 */
    private String runId;
}
