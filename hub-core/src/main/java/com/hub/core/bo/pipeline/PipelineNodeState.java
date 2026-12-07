package com.hub.core.bo.pipeline;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 有界节点检查点，不包含样本载荷或租约。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineNodeState {

    /** 已原子提交的输入序号。 */
    private long inputOffset;

    /** 已处理输入数量。 */
    private long inputCount;

    /** 已提交输出数量。 */
    private long outputCount;

    /** 无输出的输入数量。 */
    private long filteredCount;

    /** 实际累积执行耗时。 */
    private long elapsedMillis;

    /** 已经提交的输出分片数量。 */
    private int shardCount;

    /** 节点运行或完成状态。 */
    private String status;
}
