package com.hub.core.vo.report;

import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 当前答案的单次复核记录。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AnswerReviewVO {

    /** 已认证的评审员标识。 */
    private String reviewerId;

    /** 语义结论。 */
    private String verdict;

    /** 拒答正文是否夹带事实，非拒答时为空。 */
    private Boolean containsFacts;

    /** 复核依据。 */
    private String comment;

    /** 服务端写入时间。 */
    private OffsetDateTime reviewedAt;
}
