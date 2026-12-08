package com.hub.controlplane.entity.dataset;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** LineageEdgeProjection 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LineageEdgeProjection {

    /** 业务生成的标识。 */
    private String id;

    /** 同项目血缘的父版本标识。 */
    private String parentVersionId;

    /** 同项目血缘的子版本标识。 */
    private String childVersionId;

    /** 产生血缘边的算子及固定版本。 */
    private String operatorVersion;

    /** 产生当前血缘边的真实任务标识。 */
    private String runId;

    /** 错误归因标签的 JSON 数组。 */
    private String errorTags;
}
