package com.hub.core.contract.gate;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.RegressionUnit;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Data;

/** 相对基线退化规则声明，保存容忍度、单位和指标方向；回归计算由业务引擎执行。 */
@Data
public final class RelativeRegressionPolicy implements GatePolicy {

    /** 门禁规则标识。 */
    @NotBlank
    private final String ruleId;

    /** 指标键，用于关联评分、报告和门禁规则。 */
    @NotBlank
    private final String metric;

    /** 回归容忍度使用绝对值单位或相对比例。 */
    @NotNull
    private final RegressionUnit unit;

    /** 有限且非负的回归容忍度；比例 0.05 表示百分之五。 */
    @NotNull
    @DecimalMin("0.0")
    private final Double tolerance;

    /** 指标是否越大越好，供业务引擎判断退化方向。 */
    @NotNull
    private final Boolean higherIsBetter;

    /**
     * 构建相对基线退化规则声明，检查字段约束并保护不可变性。
     *
     * @param ruleId 门禁规则标识。
     * @param metric 指标键，用于关联评分、报告和门禁规则。
     * @param unit 回归容忍度使用绝对值单位或相对比例。
     * @param tolerance 有限且非负的回归容忍度；比例 0.05 表示百分之五。
     * @param higherIsBetter 指标是否越大越好，供业务引擎判断退化方向。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public RelativeRegressionPolicy(
            @JsonProperty("ruleId") String ruleId,
            @JsonProperty("metric") String metric,
            @JsonProperty("unit") RegressionUnit unit,
            @JsonProperty("tolerance") Double tolerance,
            @JsonProperty("higherIsBetter") Boolean higherIsBetter) {
        this.ruleId = ContractChecks.text(ruleId, "ruleId");
        this.metric = ContractChecks.text(metric, "metric");
        this.unit = ContractChecks.required(unit, "unit");
        this.tolerance = ContractChecks.range(tolerance, 0.0, Double.MAX_VALUE, "tolerance");
        this.higherIsBetter = ContractChecks.required(higherIsBetter, "higherIsBetter");
    }
}
