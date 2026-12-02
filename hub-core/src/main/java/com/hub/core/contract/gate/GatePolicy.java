package com.hub.core.contract.gate;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import jakarta.validation.constraints.NotBlank;

/**
 * 门禁规则的密封契约，限定可恢复的规则类型；指标比较和结论聚合由业务引擎执行。
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
@JsonSubTypes({
        @JsonSubTypes.Type(value = AbsoluteThresholdPolicy.class, name = "ABSOLUTE"),
        @JsonSubTypes.Type(value = RelativeRegressionPolicy.class, name = "REGRESSION"),
        @JsonSubTypes.Type(value = HardBlockerPolicy.class, name = "HARD_BLOCKER")
})
public sealed interface GatePolicy permits AbsoluteThresholdPolicy, RelativeRegressionPolicy, HardBlockerPolicy {

    /**
     * 返回规则标识，供业务引擎关联逐条判定明细。
     *
     * @return 非空白规则标识。
     */
    @NotBlank
    String getRuleId();

    /**
     * 返回规则关注的指标键。
     *
     * @return 非空白指标键。
     */
    @NotBlank
    String getMetric();
}
