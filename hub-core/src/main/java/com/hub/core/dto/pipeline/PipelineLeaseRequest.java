package com.hub.core.dto.pipeline;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 受保护流水线协议使用的当前代次租约。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineLeaseRequest {

    /** 当前 Worker 领取的随机租约。 */
    @NotBlank
    @ToString.Exclude
    private String leaseToken;
}
