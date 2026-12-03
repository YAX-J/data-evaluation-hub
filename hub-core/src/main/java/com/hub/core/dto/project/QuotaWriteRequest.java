package com.hub.core.dto.project;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

/** 项目资源上限；零表示不允许继续消耗，非无限制。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuotaWriteRequest {
    /** 项目存储上限，单位字节。 */
    @NotNull @Min(0) @Max(9007199254740991L)
    private Long storageLimitBytes;

    /** 每个 UTC 自然月的 Token 上限。 */
    @NotNull @Min(0) @Max(9007199254740991L)
    private Long monthlyTokenLimit;

}
