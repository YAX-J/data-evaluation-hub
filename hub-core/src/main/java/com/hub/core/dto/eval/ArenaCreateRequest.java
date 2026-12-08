package com.hub.core.dto.eval;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;

/** 从同一评测的两个已推理模型生成盲测工作项。 */
@Data
public class ArenaCreateRequest {

    /** 评测任务标识。 */
    @NotBlank
    @Size(max = 128)
    private String evaluationId;

    /** 被测版本之一。 */
    @NotBlank
    @Size(max = 128)
    private String firstSutId;

    /** 另一个被测版本。 */
    @NotBlank
    @Size(max = 128)
    private String secondSutId;

    /** 待生成的问题数量。 */
    @Min(1)
    @Max(100)
    private int count = 10;

    /** 每个问题需要的独立评审票数。 */
    @Min(2)
    @Max(10)
    private int votesRequired = 3;

    /** 任务有效分钟数。 */
    @Min(5)
    @Max(10080)
    private int ttlMinutes = 1440;

    /** 可选的维度标签。 */
    @Size(max = 8)
    private List<@NotBlank @Size(max = 40) String> dimensions = List.of();

    /** 是否执行套件中固定的成对裁判。 */
    private boolean autoJudge;
}
