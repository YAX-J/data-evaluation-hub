package com.hub.core.dto.project;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

/** 任务完成或取消后结算一次预占；同内容重放幂等。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuotaSettlementRequest {
    /** 实际新增存储字节数，不得超过预占。 */
    @NotNull @Min(0)
    private Long storageBytes;

    /** 实际消耗 Token 数，不得超过预占。 */
    @NotNull @Min(0)
    private Long tokens;

}
