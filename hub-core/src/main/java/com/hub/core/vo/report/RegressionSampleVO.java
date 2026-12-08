package com.hub.core.vo.report;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 一条同内容样本的回归结果。 */
@Data
@AllArgsConstructor
public class RegressionSampleVO {

    /** 样本标识。 */
    private final String sampleId;

    /** 基线响应显示文本。 */
    private final String baseline;

    /** 候选响应显示文本。 */
    private final String candidate;

    /** 基线分。 */
    private final double baselineScore;

    /** 候选分。 */
    private final double candidateScore;

    /** 候选减基线。 */
    private final double delta;
}
