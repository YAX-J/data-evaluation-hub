package com.hub.core.dto.dataset;

import com.hub.core.enums.PrivacyEvidenceKind;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 管理员人工复核记录；必须显式绑定证据种类，不能冒充自动敏感信息或相似度检测。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatasetReviewRequest {

    /** 人工隐私审核结论。 */
    @NotNull
    private Boolean privacyPassed;

    /**
     * 本次隐私复核绑定的证据种类；即使复核不通过也必须显式给出，避免隐含语义。
     *
     * <p>自动脱敏证据只能由服务端从真实算子执行派生，请求字段不能冒充自动检测结果。
     */
    @NotNull
    private PrivacyEvidenceKind privacyEvidence;

    /**
     * 仅在人工确认证据时必须为 true，表示管理员逐条确认该版本不含 PII 敏感字段。
     *
     * <p>该标记是结构化留痕，不能被自动脱敏结论替代，也不能用于冒充算子执行。
     */
    private Boolean noSensitiveFieldsConfirmed;

    /** 人工防泄漏审核结论。 */
    @NotNull
    private Boolean leakagePassed;

    /** 复核依据与说明，不填写原始敏感数据。 */
    @NotBlank
    @Size(max = 1000)
    private String reason;
}
