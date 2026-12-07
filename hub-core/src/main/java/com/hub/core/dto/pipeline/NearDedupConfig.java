package com.hub.core.dto.pipeline;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 近重复查重参数。 */
@Data
@NoArgsConstructor
public class NearDedupConfig {

    /** 创建词项指纹的文本字段。 */
    @Size(min = 1, max = 128)
    private String textField = "prompt";

    /** Jaccard 相似度百分比下限。 */
    @Min(50)
    @Max(100)
    private int thresholdPercent = 85;
}
