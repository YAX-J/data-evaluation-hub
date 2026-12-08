package com.hub.core.dto.sut;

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
    @Min(0)
    private long tokenBudget;
}
