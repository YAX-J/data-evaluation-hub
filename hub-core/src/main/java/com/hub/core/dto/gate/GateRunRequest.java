package com.hub.core.dto.gate;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 固定评测与可选 CI 审计来源。 */
@Data
public class GateRunRequest {

    /** 目标聚合评测任务。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String taskId;

    /** 多 SUT 任务中的候选版本。 */
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String sutId;

    /** CI 报告对应的提交 SHA。 */
    @NotBlank
    @Pattern(regexp = "[0-9a-f]{40}|[0-9a-f]{64}")
    private String commitSha;

    /** GitLab 合并请求的项目内编号。 */
    @Pattern(regexp = "[1-9][0-9]{0,17}")
    private String mrId;

    /** CI 流水线的审计地址，服务不会使用它发送请求。 */
    @Size(max = 1000)
    private String pipelineUrl;

    /** Jenkins 构建号，仅用于已配置的固定作业。 */
    @Pattern(regexp = "[1-9][0-9]{0,17}")
    private String buildNumber;
}
