package com.hub.core.vo.report;

import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 单题证据投影，仅包含核对正文所需的字段。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AnswerEvidenceVO {

    /** 样本标识。 */
    private String sampleId;

    /** 固定版本的问题。 */
    private String prompt;

    /** 冻结的可答预期，未标注时为空。 */
    private Boolean answerable;

    /** 冻结的参考答案。 */
    private String expectedAnswer;

    /** 拒答模板。 */
    private List<String> refusals;

    /** 冻结时确认不存在的标题。 */
    private List<String> absentTitles;

    /** 冻结来源和原句。 */
    private List<Source> sources;

    /** 实际回答正文。 */
    private String answer;

    /** 被测对象结束原因。 */
    private String doneReason;

    /** 被测对象声明的证据充分性。 */
    private Boolean evidenceSufficient;

    /** 原序保留候选片段，下标加一即正文编号。 */
    private List<Citation> citations;

    /** 原始自动评分。 */
    private Map<String, Double> scores;

    /** 自动评分原因。 */
    private Map<String, String> reasons;

    /** 调用失败时的安全错误码。 */
    private String errorCode;

    /** 绑定项目、父任务、被测版本、样本与当前输出的指纹。 */
    private String answerFingerprint;

    /** 当前答案的复核历史，最新在前。 */
    private List<AnswerReviewVO> reviews;

    /** 冻结来源。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Source {

        /** 来源类型。 */
        private String kind;

        /** 原始来源标识。 */
        private String id;

        /** 冻结版本。 */
        private String version;

        /** 预期覆盖的原句。 */
        private List<String> quotes;
    }

    /** 返回的候选片段。 */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Citation {

        /** 实际来源类型。 */
        private String kind;

        /** 文章标识。 */
        private String postId;

        /** 文章标题。 */
        private String title;

        /** 来源版本，未返回时为空串。 */
        private String version;

        /** 来源中的分块编号。 */
        private String chunkIndex;

        /** 片段原文。 */
        private String snippet;
    }
}
