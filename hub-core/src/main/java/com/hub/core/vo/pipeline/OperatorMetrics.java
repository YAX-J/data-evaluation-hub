package com.hub.core.vo.pipeline;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Builder;
import lombok.Data;

/** 算子执行计数与耗时的数据载体；扩展算子的输出数量可以大于输入数量。 */
@Data
public final class OperatorMetrics {

    /** 处理的输入样本数，必须非负。 */
    @PositiveOrZero
    private final long inputCount;

    /** 产生的输出样本数，扩展场景允许多于输入数。 */
    @PositiveOrZero
    private final long outputCount;

    /** 过滤的样本数，必须非负。 */
    @PositiveOrZero
    private final long filteredCount;

    /** 处理失败的样本数，必须非负。 */
    @PositiveOrZero
    private final long errorCount;

    /** 本次处理耗时，单位毫秒且非负。 */
    @PositiveOrZero
    private final long durationMs;

    /**
     * 构建算子执行计数与耗时的数据载体，检查字段约束并保护不可变性。
     *
     * @param inputCount 处理的输入样本数，必须非负。
     * @param outputCount 产生的输出样本数，扩展场景允许多于输入数。
     * @param filteredCount 过滤的样本数，必须非负。
     * @param errorCount 处理失败的样本数，必须非负。
     * @param durationMs 本次处理耗时，单位毫秒且非负。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public OperatorMetrics(
            @JsonProperty("inputCount") long inputCount,
            @JsonProperty("outputCount") long outputCount,
            @JsonProperty("filteredCount") long filteredCount,
            @JsonProperty("errorCount") long errorCount,
            @JsonProperty("durationMs") long durationMs) {
        this.inputCount = ContractChecks.nonNegative(inputCount, "inputCount");
        this.outputCount = ContractChecks.nonNegative(outputCount, "outputCount");
        this.filteredCount = ContractChecks.nonNegative(filteredCount, "filteredCount");
        this.errorCount = ContractChecks.nonNegative(errorCount, "errorCount");
        this.durationMs = ContractChecks.nonNegative(durationMs, "durationMs");
    }
}
