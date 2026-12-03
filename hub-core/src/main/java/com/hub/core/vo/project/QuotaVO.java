package com.hub.core.vo.project;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

/** 项目配额及当前 UTC 月实际用量与未结算预占。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuotaVO {
    /** 存储上限字节数。 */

    private long storageLimitBytes;

    /** 累计已用存储字节数。 */

    private long storageUsedBytes;

    /** 尚未结算的存储预占。 */

    private long storageReservedBytes;

    /** 月度 Token 上限。 */

    private long monthlyTokenLimit;

    /** 当前 UTC 月实际用量。 */

    private long monthlyTokensUsed;

    /** 当前 UTC 月未结算的 Token 预占。 */

    private long monthlyTokensReserved;

    /** 用量所属 UTC 月，格式 yyyy-MM。 */

    private String month;

}
