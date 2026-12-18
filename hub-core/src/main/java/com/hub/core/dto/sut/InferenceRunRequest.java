package com.hub.core.dto.sut;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 发起固定 SUT 和已发布评测数据版本的推理任务。 */
@Data
public class InferenceRunRequest {

    /** 显示名称。 */
    @NotBlank
    @Size(max = 200)
    private String name;

    /** 同项目 SUT 登记标识。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String targetId;

    /** 同项目数据集。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String datasetId;

    /** 已发布数据版本。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String datasetVersionId;

    /** 为空执行全量，五到十表示分层预检百分比。 */
    @Min(5)
    @Max(10)
    private Integer previewPercent;

    /** 单任务同时执行样本的上界。 */
    @Min(1)
    @Max(32)
    private int concurrency = 8;

    /** 控制面 Token 预算上界。 */
    @Min(1)
    private long tokenBudget;

    /** 发布评测绑定的完整提交摘要，普通评测可省略。 */
    @Pattern(regexp = "[0-9a-f]{40}|[0-9a-f]{64}")
    private String commitSha;

    /** 性能验收时只采集本次真实调用，禁止读写预测缓存。 */
    private boolean performanceMode;

    /** 每条样本独立重复采样次数（1 至 10），缺省按单次执行。 */
    @Min(1)
    @Max(10)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Integer repeatN;
}
