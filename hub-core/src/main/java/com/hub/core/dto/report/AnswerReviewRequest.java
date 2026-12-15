package com.hub.core.dto.report;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 评审员对当前答案的语义判断。身份和时间均由服务端确定。 */
@Data
public class AnswerReviewRequest {

    /** 读取证据时返回的任务、样本与答案指纹。 */
    @NotBlank
    @Pattern(regexp = "[a-f0-9]{64}")
    private String answerFingerprint;

    /** 正确、错误或仍需复核。 */
    @NotBlank
    @Pattern(regexp = "CORRECT|INCORRECT|UNSURE")
    private String verdict;

    /** 仅拒答时必填，标记正文是否夹带事实。 */
    private Boolean containsFacts;

    /** 复核依据。 */
    @NotBlank
    @Size(max = 1000)
    private String comment;
}
