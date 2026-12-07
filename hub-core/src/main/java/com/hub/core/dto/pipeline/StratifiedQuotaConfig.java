package com.hub.core.dto.pipeline;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 按标签分层保留样本的参数。 */
@Data
@NoArgsConstructor
public class StratifiedQuotaConfig {

    /** 标签或意图字段。 */
    @Size(min = 1, max = 128)
    private String labelField = "label";

    /** 每个不同标签保留上限。 */
    @Min(1)
    @Max(1000000)
    private int limitPerLabel;
}
