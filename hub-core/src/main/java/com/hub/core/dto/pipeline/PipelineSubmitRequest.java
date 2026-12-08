package com.hub.core.dto.pipeline;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 加工服务向控制面创建预算任务与新草稿的请求。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineSubmitRequest {

    /** 已持久化的加工服务运行标识。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String runId;

    /** 已冻结的流水线标识。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String pipelineId;

    /** 原始输入与新产出所属数据集。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String datasetId;

    /** 已经发布且只含一个分区的输入版本。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String datasetVersionId;

    /** 冻结图与插件绑定的 SHA-256。 */
    @NotBlank
    @Pattern(regexp = "[a-f0-9]{64}")
    private String definitionHash;

    /** 本项目冻结算子引用。 */
    @NotNull
    @Size(min = 1, max = 32)
    private List<String> pluginReferences;

    /** 冻结图所有最终输出节点的插件登记；旧任务没有此字段，因此不能生成自动证据。 */
    @Size(min = 1, max = 32)
    private List<@NotBlank String> outputPluginReferences;

    /** 提交时固定的输出存储预算。 */
    @Positive
    @Max(1073741824)
    private long storageBytes;

    /** 运行提交时申请的 Token 上界。 */
    @Min(0)
    @Max(5000000)
    private long tokenBudget;
}
