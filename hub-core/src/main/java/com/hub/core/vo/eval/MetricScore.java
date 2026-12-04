package com.hub.core.vo.eval;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Data;

/** 单项指标的归一化得分、原始值及通过标记；模型不推导业务评分或通过结论。 */
@Data
public final class MetricScore {

    /** 指标键，用于关联评分、报告和门禁规则。 */
    @NotBlank
    private final String metric;

    /** 有限且位于闭区间 [0, 1] 的归一化得分。 */
    @NotNull
    @DecimalMin("0.0")
    @DecimalMax("1.0")
    private final Double score;

    /** 原始指标单位的分值，未知时为空。 */
    private final Double rawScore;

    /** 评判器显式提供的通过标记，模型不根据分数推导。 */
    private final boolean passed;

    /** 判定原因或评分解释。 */
    @NotBlank
    private final String reason;

    /**
     * 构建单项指标的归一化得分、原始值及通过标记，检查字段约束并保护不可变性。
     *
     * @param metric 指标键，用于关联评分、报告和门禁规则。
     * @param score 有限且位于闭区间 [0, 1] 的归一化得分。
     * @param rawScore 原始指标单位的分值，未知时为空。
     * @param passed 评判器显式提供的通过标记，模型不根据分数推导。
     * @param reason 判定原因或评分解释。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public MetricScore(
            @JsonProperty("metric") String metric,
            @JsonProperty("score") Double score,
            @JsonProperty("rawScore") Double rawScore,
            @JsonProperty("passed") boolean passed,
            @JsonProperty("reason") String reason) {
        this.metric = ContractChecks.text(metric, "metric");
        this.score = ContractChecks.range(score, 0.0, 1.0, "score");
        this.rawScore = ContractChecks.optionalNumber(rawScore, "rawScore");
        this.passed = passed;
        this.reason = ContractChecks.text(reason, "reason");
    }
}
