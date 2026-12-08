package com.hub.core.vo.report;

import java.math.BigDecimal;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 真实计费用量及可观测缓存命中率。 */
@Data
@AllArgsConstructor
public class ReportUsageVO {

    /** 本次实际计费输入用量，无法确定时为空。 */
    private final Long inputTokens;

    /** 本次实际计费输出用量，无法确定时为空。 */
    private final Long outputTokens;

    /** 可观测缓存命中占比。 */
    private final Double cacheHitRate;

    /** 总推理成本，未知时为空。 */
    private final BigDecimal cost;

    /** 计价币种。 */
    private final String currency;
}
