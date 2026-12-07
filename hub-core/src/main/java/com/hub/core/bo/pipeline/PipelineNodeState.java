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

    /** 已提交批次中模型返回的累计 Token。 */
    private long tokens;

    /**
     * 创建不消耗模型额度的初始节点或兼容历史调用。
     *
     * @param inputOffset 已提交偏移。
     * @param inputCount 输入数。
     * @param outputCount 输出数。
     * @param filteredCount 过滤数。
     * @param elapsedMillis 耗时。
     * @param shardCount 输出分片数。
     * @param status 节点状态。
     */
    public PipelineNodeState(
            long inputOffset,
            long inputCount,
            long outputCount,
            long filteredCount,
            long elapsedMillis,
            int shardCount,
            String status) {
        this(
                inputOffset,
                inputCount,
                outputCount,
                filteredCount,
                elapsedMillis,
                shardCount,
                status,
                0);
    }
}
