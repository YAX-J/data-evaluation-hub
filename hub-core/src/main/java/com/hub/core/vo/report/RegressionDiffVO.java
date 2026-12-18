package com.hub.core.vo.report;

import lombok.Getter;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.Data;

/** 同套件、同口径回归统计及当前明细页。 */
@Data
@RequiredArgsConstructor
public class RegressionDiffVO {

    /** 变好样本数。 */
    private final long improved;

    /** 持平样本数。 */
    private final long unchanged;

    /** 退化样本数。 */
    private final long regressed;

    /** 基线独有或候选指纹不同的样本数。 */
    private final long baselineOnly;

    /** 候选独有或基线指纹不同的样本数。 */
    private final long candidateOnly;

    /** 已配对但至少一侧缺失指标的样本数。 */
    private final long unscored;

    /** 页码。 */
    private final int page;

    /** 每页大小。 */
    private final int pageSize;

    /** 当前筛选条件的可比较样本总数。 */
    private final long total;

    /** 固定对比指标。 */
    private final String metric;

    /** 基线被测版本。 */
    private final String baselineSutId;

    /** 候选被测版本。 */
    private final String candidateSutId;

    /** 当前页样本。 */
    private final List<RegressionSampleVO> items;

    /** 同一指纹配对样本的双侧检验概率。 */
    @Getter(onMethod_ = @JsonProperty("pValue"))
    private Double pValue;

    /** 以 0.05 为显著性水平，样本不足时为空。 */
    private Boolean statisticallySignificant;

    /** 实际检验方法。 */
    private String testMethod;
}
