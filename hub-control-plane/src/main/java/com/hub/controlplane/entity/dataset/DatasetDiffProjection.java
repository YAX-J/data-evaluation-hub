package com.hub.controlplane.entity.dataset;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** DatasetDiffProjection 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatasetDiffProjection {

    /** 新版本中新增的样本数量。 */
    private long added;

    /** 旧版本中被删除的样本数量。 */
    private long removed;

    /** 内容摘要或分区发生变化的样本数量。 */
    private long changed;

    /** 内容摘要及分区均未改变的样本数量。 */
    private long unchanged;
}
