package com.hub.core.dto.dataset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 指定已发布版本的共享申请，不转授源项目权限。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SharingRequest {

    /** 申请版本。 */
    @NotBlank
    @Size(max = 128)
    private String versionId;

    /** 申请的可见性。 */
    @NotBlank
    @Pattern(regexp = "SHARED|PUBLIC")
    private String targetVisibility;

    /** 合规依据。 */
    @NotBlank
    @Size(max = 1000)
    private String reason;
}
