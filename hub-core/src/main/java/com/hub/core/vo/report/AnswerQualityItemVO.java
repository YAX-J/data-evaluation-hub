package com.hub.core.vo.report;

import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 用于跨版本配对和语义统计的一题，不包含题面、答案、评审员或复核说明。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AnswerQualityItemVO {

    /** 冻结样本标识。 */
    private String sampleId;

    /** 仅允许同一套件内指纹与题号均相同的输入参与比较。 */
    private String sampleHash;

    /** 来源数据的题型标签，未标注时为空。 */
    private String category;

    /** 冻结标注是否可答，未标注时不计入拒答率。 */
    private Boolean answerable;

    /** 正常回答、明确拒答、调用失败或无法识别的输出。 */
    private String outcome;

    /** 评判器原始通过标记，缺失指标保留为未评分。 */
    private Map<String, Boolean> passed;

    /** 当前答案指纹的最新复核结论，未复核为空。 */
    private String verdict;
}
