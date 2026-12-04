package com.hub.core.vo.eval;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.PairwiseOutcome;
import com.hub.core.util.ContractChecks;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Data;

/** 成对评测结果，显式记录左右得分、胜负或待复核状态，不在模型中推算胜者。 */
@Data
public final class PairwiseResult {

    /** 左胜、右胜、平局或待复核的显式结果。 */
    @NotNull
    private final PairwiseOutcome outcome;

    /** 左侧预测的指标得分。 */
    @NotNull
    @Valid
    private final MetricScore leftScore;

    /** 右侧预测的指标得分。 */
    @NotNull
    @Valid
    private final MetricScore rightScore;

    /** 判定原因或评分解释。 */
    @NotBlank
    private final String reason;

    /**
     * 构建成对评测结果，检查字段约束并保护不可变性。
     *
     * @param outcome 左胜、右胜、平局或待复核的显式结果。
     * @param leftScore 左侧预测的指标得分。
     * @param rightScore 右侧预测的指标得分。
     * @param reason 判定原因或评分解释。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public PairwiseResult(
            @JsonProperty("outcome") PairwiseOutcome outcome,
            @JsonProperty("leftScore") MetricScore leftScore,
            @JsonProperty("rightScore") MetricScore rightScore,
            @JsonProperty("reason") String reason) {
        this.outcome = ContractChecks.required(outcome, "outcome");
        this.leftScore = ContractChecks.required(leftScore, "leftScore");
        this.rightScore = ContractChecks.required(rightScore, "rightScore");
        this.reason = ContractChecks.text(reason, "reason");
    }
}
