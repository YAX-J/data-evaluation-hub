package com.hub.core.dto.dataset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 管理员对真实共享申请作出决定。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SharingDecisionRequest {

    /** 是否批准。 */
    @NotNull
    private Boolean approved;

    /** 审批依据。 */
    @NotBlank
    @Size(max = 1000)
    private String reason;
}
