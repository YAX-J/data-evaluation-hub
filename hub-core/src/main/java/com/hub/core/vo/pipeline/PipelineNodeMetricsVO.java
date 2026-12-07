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

    /** 已提交批次的真实模型 Token 数。 */
    private long tokens;

    /**
     * 创建无需模型计量的节点统计。
     *
     * @param nodeId 节点。
     * @param inputCount 实际输入数。
     * @param outputCount 实际输出数。
     * @param filteredCount 过滤数。
     * @param elapsedMillis 实际耗时。
     * @param status 当前状态。
     */
    public PipelineNodeMetricsVO(
            String nodeId,
            long inputCount,
            long outputCount,
            long filteredCount,
            long elapsedMillis,
            String status) {
        this(nodeId, inputCount, outputCount, filteredCount, elapsedMillis, status, 0);
    }
}
