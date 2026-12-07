package com.hub.core.dto.pipeline;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 文本质量筛选参数。 */
@Data
@NoArgsConstructor
public class TextQualityConfig {

    /** 要校验的文本字段。 */
    @Size(min = 1, max = 128)
    private String textField = "prompt";

    /** 最短 Unicode 字符数。 */
    @Min(0)
    @Max(262144)
    private int minLength = 1;

    /** 最长 Unicode 字符数。 */
    @Min(0)
    @Max(262144)
    private int maxLength = 262144;

    /** 允许的最大噪声比例，单位为百分比。 */
    @Min(0)
    @Max(100)
    private int maxNoisePercent = 100;

    /** 要求识别的主要语种。 */
    @Pattern(regexp = "ANY|ZH|EN|JA|KO|RU|AR")
    private String language = "ANY";

    /** 大小写不敏感的字面词库。 */
    @Size(max = 64)
    private List<@Size(min = 1, max = 128) String> blockedTerms = List.of();
}
