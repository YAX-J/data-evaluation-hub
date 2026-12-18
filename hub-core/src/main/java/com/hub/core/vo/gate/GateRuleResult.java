package com.hub.core.vo.gate;

import lombok.Getter;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.GateStatus;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Data;

/** 单条门禁规则的判定数据；不可用的当前值或基线值保留为空。 */
@Data
public final class GateRuleResult {

    /** 门禁规则标识。 */
    @NotBlank
    private final String ruleId;

    /** 指标键，用于关联评分、报告和门禁规则。 */
    @NotBlank
    private final String metric;

    /** 业务引擎提供的门禁或单条规则状态。 */
    @NotNull
    private final GateStatus status;

    /** 判定原因或评分解释。 */
    @NotBlank
    private final String reason;

    /** 当前版本的原始指标值，不可用时为空。 */
    private final Double currentValue;

    /** 基线版本的原始指标值，不可用时为空。 */
    private final Double baselineValue;

    /**
     * 构建单条门禁规则的判定数据，检查字段约束并保护不可变性。
     *
     * @param ruleId 门禁规则标识。
     * @param metric 指标键，用于关联评分、报告和门禁规则。
     * @param status 业务引擎提供的门禁或单条规则状态。
     * @param reason 判定原因或评分解释。
     * @param currentValue 当前版本的原始指标值，不可用时为空。
     * @param baselineValue 基线版本的原始指标值，不可用时为空。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    public GateRuleResult(String ruleId, String metric, GateStatus status, String reason, Double currentValue,
            Double baselineValue) {
        this(ruleId, metric, status, reason, currentValue, baselineValue, null);
    }

    /** 配对检验双侧概率。 */
    @JsonProperty("pValue")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Getter(onMethod_ = @JsonProperty("pValue"))
    private final Double pValue;

    /**
     * 构建单条门禁规则的判定数据，检查字段约束并保护不可变性。
     *
     * @param ruleId 门禁规则标识。
     * @param metric 指标键，用于关联评分、报告和门禁规则。
     * @param status 业务引擎提供的门禁或单条规则状态。
     * @param reason 判定原因或评分解释。
     * @param currentValue 当前版本的原始指标值，不可用时为空。
     * @param baselineValue 基线版本的原始指标值，不可用时为空。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     * @param pValue 配对检验概率。
     */
    @Builder
    @JsonCreator
    public GateRuleResult(
            @JsonProperty("ruleId") String ruleId,
            @JsonProperty("metric") String metric,
            @JsonProperty("status") GateStatus status,
            @JsonProperty("reason") String reason,
            @JsonProperty("currentValue") Double currentValue,
            @JsonProperty("baselineValue") Double baselineValue,
            @JsonProperty("pValue") Double pValue) {
        this.pValue = ContractChecks.optionalNumber(pValue, "pValue");
        this.ruleId = ContractChecks.text(ruleId, "ruleId");
        this.metric = ContractChecks.text(metric, "metric");
        this.status = ContractChecks.required(status, "status");
        this.reason = ContractChecks.text(reason, "reason");
        this.currentValue = ContractChecks.optionalNumber(currentValue, "currentValue");
        this.baselineValue = ContractChecks.optionalNumber(baselineValue, "baselineValue");
    }
}
