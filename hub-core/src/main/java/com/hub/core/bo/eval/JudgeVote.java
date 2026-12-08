package com.hub.core.bo.eval;

import lombok.Data;

/** Spring AI 裁判结构化响应。胜负由受控枚举文案表达。 */
@Data
public class JudgeVote {

    /** LEFT、RIGHT 或 TIE。 */
    private String winner;

    /** 左侧归一化评分。 */
    private Double leftScore;

    /** 右侧归一化评分，单点时可使用零。 */
    private Double rightScore;

    /** 不含凭证的简短评分说明。 */
    private String reason;
}
