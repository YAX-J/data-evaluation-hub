package com.hub.core.dto.dataset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 管理员人工复核记录；不能冒充自动敏感信息或相似度检测。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatasetReviewRequest {

    /** 人工隐私审核结论。 */
    @NotNull
    private Boolean privacyPassed;

    /** 人工防泄漏审核结论。 */
    @NotNull
    private Boolean leakagePassed;

    /** 复核依据与说明，不填写原始敏感数据。 */
    @NotBlank
    @Size(max = 1000)
    private String reason;
}
