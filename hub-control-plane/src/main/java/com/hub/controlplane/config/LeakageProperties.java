package com.hub.controlplane.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 服务端防泄漏策略，提交者不能通过请求参数放宽发布标准。 */
@Data
@Validated
@ConfigurationProperties("hub.leakage")
public class LeakageProperties {

    /** Unicode 字符片段长度。 */
    @Min(1)
    @Max(10)
    private int ngramSize = 3;

    /** Jaccard 或扩展相似度命中阈值。 */
    @DecimalMin("0.01")
    @DecimalMax("1.0")
    private double similarityThreshold = 0.8;

    /** 默认任何污染均拦截。 */
    @DecimalMin("0.0")
    @DecimalMax("1.0")
    private double maxPollutionRate = 0.0;

    /** 本地精确比较的显式计算预算，超限失败，不截断报告。 */
    @Min(1)
    private long maxComparisons = 5_000_000;

    /** 单条文本上界，超限必须更换执行器或调整受控策略。 */
    @Min(1)
    @Max(1048576)
    private int maxTextCodePoints = 100_000;
}
