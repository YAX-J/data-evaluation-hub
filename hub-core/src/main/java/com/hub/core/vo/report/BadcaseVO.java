package com.hub.core.vo.report;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 标记了错误模式和真实预测的难例。 */
@Data
@AllArgsConstructor
public class BadcaseVO {

    /** 难例行标识。 */
    private final String id;

    /** 数据集样本标识。 */
    private final String sampleId;

    /** 被测版本。 */
    private final String sutId;

    /** 发布时的原始输入。 */
    private final String input;

    /** 参考答案。 */
    private final String expected;

    /** 预测文本。 */
    private final String actual;

    /** 安全错误归因。 */
    private final String reason;

    /** 稳定聚类标签。 */
    private final String category;

    /** 最低已观测评分。 */
    private final Double score;

    /** 最近一次回流创建的版本标识。 */
    private final String feedbackDatasetVersionId;

    /** 未回流时为空，失败或取消后允许重新选择。 */
    private final FeedbackProgressVO feedback;
}
