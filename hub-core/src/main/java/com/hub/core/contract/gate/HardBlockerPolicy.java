package com.hub.core.contract.gate;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import lombok.Builder;
import lombok.Data;

/** 逐样本安全红线声明，要求对应指标全部通过，不能用聚合平均分替代。 */
@Data
public final class HardBlockerPolicy implements GatePolicy {

    /** 门禁规则标识。 */
    @NotBlank
    private final String ruleId;

    /** 指标键，用于关联评分、报告和门禁规则。 */
    @NotBlank
    private final String metric;

    /**
     * 构建逐样本安全红线声明，检查字段约束并保护不可变性。
     *
     * @param ruleId 门禁规则标识。
     * @param metric 指标键，用于关联评分、报告和门禁规则。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public HardBlockerPolicy(
            @JsonProperty("ruleId") String ruleId,
            @JsonProperty("metric") String metric) {
        this.ruleId = ContractChecks.text(ruleId, "ruleId");
        this.metric = ContractChecks.text(metric, "metric");
    }
}
