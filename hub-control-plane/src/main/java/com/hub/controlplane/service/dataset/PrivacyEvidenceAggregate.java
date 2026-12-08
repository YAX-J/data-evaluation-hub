package com.hub.controlplane.service.dataset;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 单个流水线分片聚合出的脱敏执行证据，仅作为控制面内部事务参数。
 *
 * <p>该载体不对外暴露，也不接受前端输入；字段来自控制面解码的真实分片和冻结任务元数据。
 */
@Data
@AllArgsConstructor
public final class PrivacyEvidenceAggregate {

    /** 当前分片是否每一行都带真实脱敏算子标记。 */
    private final boolean covered;

    /** 当前分片累计替换或安全标记数量。 */
    private final long redactedCount;

    /** 冻结的脱敏算子标识。 */
    private final String operatorId;

    /** 冻结的脱敏算子版本。 */
    private final String operatorVersion;

    /** 产生当前分片的真实流水线任务标识。 */
    private final String taskId;
}
