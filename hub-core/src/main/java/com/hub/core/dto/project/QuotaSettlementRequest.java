package com.hub.core.dto.project;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 任务完成或取消后结算一次预占；同内容重放幂等。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuotaSettlementRequest {

    /** 实际新增存储字节数，不得超过预占。 */
    @NotNull
    @Min(0)
    private Long storageBytes;

    /** 实际消耗 Token 数，仅已终止推理任务允许如实结算超额。 */
    @NotNull
    @Min(0)
    private Long tokens;
}
