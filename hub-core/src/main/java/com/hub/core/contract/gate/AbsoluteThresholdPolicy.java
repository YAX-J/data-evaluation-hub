package com.hub.core.contract.gate;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.ComparisonOperator;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Data;

/** 绝对阈值规则声明，阈值使用原始指标单位；构造时不执行指标比较。 */
@Data
public final class AbsoluteThresholdPolicy implements GatePolicy {

    /** 门禁规则标识。 */
    @NotBlank
    private final String ruleId;

    /** 指标键，用于关联评分、报告和门禁规则。 */
    @NotBlank
    private final String metric;

    /** 绝对阈值比较运算符。 */
    @NotNull
    private final ComparisonOperator operator;

    /** 原始指标单位的阈值，模型不执行比较。 */
    @NotNull
    private final Double threshold;

    /**
     * 构建绝对阈值规则声明，检查字段约束并保护不可变性。
     *
     * @param ruleId 门禁规则标识。
     * @param metric 指标键，用于关联评分、报告和门禁规则。
     * @param operator 绝对阈值比较运算符。
     * @param threshold 原始指标单位的阈值，模型不执行比较。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public AbsoluteThresholdPolicy(
            @JsonProperty("ruleId") String ruleId,
            @JsonProperty("metric") String metric,
            @JsonProperty("operator") ComparisonOperator operator,
            @JsonProperty("threshold") Double threshold) {
        this.ruleId = ContractChecks.text(ruleId, "ruleId");
        this.metric = ContractChecks.text(metric, "metric");
        this.operator = ContractChecks.required(operator, "operator");
        this.threshold =
                ContractChecks.finite(ContractChecks.required(threshold, "threshold"), "threshold");
    }
}
