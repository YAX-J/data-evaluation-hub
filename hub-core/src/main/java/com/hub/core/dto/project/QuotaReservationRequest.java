package com.hub.core.dto.project;

import com.hub.core.enums.Permission;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 业务服务在提交任务前预占资源；按项目、主体及请求键幂等。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuotaReservationRequest {

    /** 稳定的任务提交键。 */
    @NotBlank
    @Size(max = 128)
    private String requestKey;

    /** 申请存储字节数。 */
    @NotNull
    @Min(0)
    private Long storageBytes;

    /** 申请的 Token 预算上界。 */
    @NotNull
    @Min(0)
    private Long tokens;

    /** 任务需要的业务权限。 */
    @NotNull
    private Permission permission;
}
