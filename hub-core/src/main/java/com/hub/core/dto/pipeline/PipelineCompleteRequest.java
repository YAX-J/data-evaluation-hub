package com.hub.core.dto.pipeline;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 完成新数据版本与真实配额结算的请求。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineCompleteRequest {

    /** 当前随机租约。 */
    @NotBlank
    @ToString.Exclude
    private String leaseToken;

    /** 本次版本受控目录内的真实清单键。 */
    @NotBlank
    private String manifestKey;

    /** 已经上传的清单字节数。 */
    @Positive
    private long manifestBytes;
}
