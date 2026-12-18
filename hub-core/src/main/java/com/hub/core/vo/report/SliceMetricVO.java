package com.hub.core.vo.report;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 单目标标签分片的有效评分统计。 */
@Data
@AllArgsConstructor
public class SliceMetricVO {

    /** 目标。 */
    private String sutId;

    /** 标签。 */
    private String tag;

    /** 指标。 */
    private String metric;

    /** 评分样本数。 */
    private long sampleCount;

    /** 均值。 */
    private double mean;

    /** 区间下界。 */
    private Double ciLow;

    /** 区间上界。 */
    private Double ciHigh;
}
