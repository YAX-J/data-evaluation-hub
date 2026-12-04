package com.hub.core.dto.registry;

import com.hub.core.enums.ManagedStatus;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 基于修订号修改启停状态。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ResourceStatusRequest {

    /** 状态。 */
    @NotNull
    private ManagedStatus status;

    /** 期望修订号。 */
    @Min(1)
    private long expectedRevision;
}
