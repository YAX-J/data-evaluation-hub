package com.hub.core.dto.gate;

import com.hub.core.enums.ComparisonOperator;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 同一指标的阈值、回归容忍度与逐样本红线配置。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class GateRuleConfig {

    /** 评测套件指标或支持的工程指标。 */
    @NotBlank
    @Size(max = 160)
    @Pattern(regexp = "[A-Za-z0-9_.:-]+")
    private String metric;

    /** 绝对阈值的比较运算。 */
    @NotNull
    private ComparisonOperator operator;

    /** 指标原始单位的阈值。 */
    @NotNull
    private Double threshold;

    /** 原始单位允许的最大退化。 */
    @DecimalMin("0")
    private Double maxRegression;

    /** 相对基线绝对值允许的最大退化比例。 */
    @DecimalMin("0")
    private Double maxRegressionRatio;

    /** 是否要求每条样本通过指标本身及当前规则。 */
    private boolean hardBlocker;

    /** 自定义指标方向，缺省时按已知指标或阈值方向推导。 */
    private Boolean higherIsBetter;
}
