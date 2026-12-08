package com.hub.core.dto.eval;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.Map;
import lombok.Data;

/** 评审员在自己所见匿名顺序下提交的偏好。 */
@Data
public class ArenaVoteRequest {

    /** 左、右、并列或均不合格。 */
    @NotBlank
    @Pattern(regexp = "LEFT|RIGHT|TIE|BOTH_BAD")
    private String preference;

    /** 可选评审说明。 */
    @Size(max = 4000)
    private String reason = "";

    /** 每个展示维度的一至五分。 */
    @NotNull
    @Size(max = 8)
    private Map<String, @NotNull @DecimalMin("1") @DecimalMax("5") BigDecimal> scores = Map.of();
}
