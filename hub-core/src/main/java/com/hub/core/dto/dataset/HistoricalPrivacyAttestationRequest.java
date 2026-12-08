package com.hub.core.dto.dataset;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 管理员对历史已发布版本补录无敏感字段的人工确认。 */
@Data
public class HistoricalPrivacyAttestationRequest {

    /** 管理员必须明确确认当前版本不含敏感字段。 */
    @NotNull
    @AssertTrue
    private Boolean noSensitiveFieldsConfirmed;

    /** 可复核的确认依据，禁止记录原始敏感信息。 */
    @NotBlank
    @Size(max = 1000)
    private String reason;
}
