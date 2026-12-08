package com.hub.core.vo.eval;

import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 样本当前评分及安全失败信息。 */
@Data
@AllArgsConstructor
public class EvalSampleScoreVO {

    /** 发布版本样本标识。 */
    private String sampleId;

    /** 被测版本登记标识。 */
    private String sutId;

    /** 可用的归一化评分。 */
    private Map<String, Double> scores;

    /** 单项评分解释或固定异常原因。 */
    private Map<String, String> reasons;

    /** 预测级错误标识。 */
    private String errorCode;
}
