package com.hub.core.vo.pipeline;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 节点级真实执行计数及耗时。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineNodeMetricsVO {

    /** 节点标识。 */
    private String nodeId;

    /** 实际处理的输入数量。 */
    private long inputCount;

    /** 实际保留或生成的输出数量。 */
    private long outputCount;

    /** 实际无输出的输入数量。 */
    private long filteredCount;

    /** 累积执行耗时毫秒。 */
    private long elapsedMillis;

    /** 节点执行状态。 */
    private String status;
}
