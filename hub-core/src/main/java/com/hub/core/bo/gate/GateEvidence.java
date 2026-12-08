package com.hub.core.bo.gate;

import java.math.BigDecimal;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 固定指标观测和安全红线的完整检查结果。 */
@Data
@AllArgsConstructor
public class GateEvidence {

    /** 完整覆盖时使用的原始单位聚合值。 */
    private final BigDecimal value;

    /** 缺失、评分失败或不达标的样本数。 */
    private final long violations;

    /** 少量违规样本标识，完整计数独立保留。 */
    private final List<String> sampleIds;
}
