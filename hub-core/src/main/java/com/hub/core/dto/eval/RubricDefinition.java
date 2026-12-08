package com.hub.core.dto.eval;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 具有稳定身份和版本的裁判量表。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class RubricDefinition {

    /** 项目内量表标识。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9._-]{1,80}")
    private String id;

    /** 版本固定，不允许发布后覆盖。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9._-]{1,32}")
    private String version;

    /** 评判维度名称。 */
    @NotBlank
    @Size(max = 100)
    private String name;

    /** 不含密钥的评分标准和等级语义。 */
    @NotBlank
    @Size(max = 4000)
    private String instructions;
}
