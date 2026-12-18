package com.hub.core.vo.report;

import java.time.OffsetDateTime;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 单次评测的指标趋势点。 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class TrendPointVO {

    /** 评测。 */
    private String taskId;

    /** 被测版本。 */
    private String sutId;

    /** 创建时间。 */
    private OffsetDateTime createdAt;

    /** 最近判定。 */
    private String gateStatus;

    /** 指标。 */
    private String metric;

    /** 均值。 */
    private Double value;

    /** 区间下限。 */
    private Double ciLow;

    /** 区间上限。 */
    private Double ciHigh;

    /** P95 延迟。 */
    private Double p95;

    /** 每样本费用。 */
    private Double costPerPrediction;

    /** 币种。 */
    private String currency;
}
