package com.hub.core.dto.project;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 项目资源上限；零表示不允许继续消耗，非无限制。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuotaWriteRequest {

    /** 项目存储上限，单位字节。 */
    @NotNull
    @Min(0)
    @Max(9007199254740991L)
    private Long storageLimitBytes;

    /** 每个 UTC 自然月的 Token 上限。 */
    @NotNull
    @Min(0)
    @Max(9007199254740991L)
    private Long monthlyTokenLimit;
}
