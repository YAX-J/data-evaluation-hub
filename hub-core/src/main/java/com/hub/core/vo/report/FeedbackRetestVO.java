package com.hub.core.vo.report;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 同一回流版本最新全量复评中的实际样本观测。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FeedbackRetestVO {

    /** 复评任务。 */
    private String taskId;

    /** 复评使用的固定套件。 */
    private String suiteId;

    /** 被测版本。 */
    private String sutId;

    /** 当前样本各有效指标的最低分，不跨套件计算差值。 */
    private Double score;
}
