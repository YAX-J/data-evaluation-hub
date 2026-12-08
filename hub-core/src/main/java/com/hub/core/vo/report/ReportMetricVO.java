package com.hub.core.vo.report;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 一个统一口径的工程或业务指标。 */
@Data
@AllArgsConstructor
public class ReportMetricVO {

    /** 稳定指标键。 */
    private final String key;

    /** 指标名称。 */
    private final String name;

    /** 使用单位。 */
    private final String unit;

    /** 数值是否越高越好。 */
    private final boolean higherIsBetter;

    /** 各被测版本的值。 */
    private final List<ReportMetricValueVO> values;
}
