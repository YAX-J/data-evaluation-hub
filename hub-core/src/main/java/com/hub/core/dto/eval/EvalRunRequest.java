package com.hub.core.dto.eval;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import lombok.Data;

/** 从不可变评测套件提交一个或多个被测版本。 */
@Data
public class EvalRunRequest {

    /** 公开任务名称。 */
    @NotBlank
    @Size(max = 180)
    private String name;

    /** 项目套件标识。 */
    @NotBlank
    @Size(max = 128)
    private String suiteId;

    /** 各被测版本的登记标识。 */
    @NotEmpty
    @Size(max = 8)
    private List<@NotBlank @Size(max = 128) String> sutIds;

    /** 单个子任务的并发数。 */
    @Min(1)
    @Max(32)
    private int concurrency = 8;

    /** 取样比例，1 表示全量。 */
    @DecimalMin("0.01")
    @DecimalMax("1")
    private BigDecimal samplingRate = BigDecimal.ONE;

    /** 每个被测版本的 Token 预占。 */
    @Min(1)
    private long tokenBudget;

    /** 发布评测绑定的完整提交摘要，普通评测可省略。 */
    @Pattern(regexp = "[0-9a-f]{40}|[0-9a-f]{64}")
    private String commitSha;

    /** 性能验收时只采集本次真实调用，禁止读写预测缓存。 */
    private boolean performanceMode;

    /** 仅重评接口在验证源任务后写入。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String sourceEvaluationId;

    /** 每条样本独立重复采样次数（1 至 10），用于评估非确定性 Agent 与模型的稳定性。 */
    @Min(1)
    @Max(10)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer repeatN;
}
