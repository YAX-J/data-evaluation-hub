package com.hub.core.vo.report;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 一个被测版本的指标及置信区间。 */
@Data
@AllArgsConstructor
public class ReportMetricValueVO {

    /** 被测版本标识。 */
    private final String sutId;

    /** 被测对象名称。 */
    private final String sutName;

    /** 观测值。 */
    private final double value;

    /** 置信区间下界，未提供时为空。 */
    private final Double ciLow;

    /** 置信区间上界，未提供时为空。 */
    private final Double ciHigh;
}
