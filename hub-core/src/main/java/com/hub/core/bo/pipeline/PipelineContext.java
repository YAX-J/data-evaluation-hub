package com.hub.core.bo.pipeline;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.DataSplit;
import com.hub.core.util.ContractChecks;
import com.hub.core.util.PayloadSnapshot;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;

/** 流水线调用上下文，固定项目、运行、输入版本和分区；授权与隔离由编排器负责。 */
@Data
public final class PipelineContext {

    /** 所属项目标识，归属和权限由业务服务校验。 */
    @NotBlank
    private final String projectId;

    /** 本次操作或流水线执行的运行标识。 */
    @NotBlank
    private final String runId;

    /** 当前算子读取的输入数据集版本标识。 */
    @NotBlank
    private final String inputVersionId;

    /** 样本用途分区，实际隔离检查由业务运行器负责。 */
    @NotNull
    private final DataSplit split;

    /** 插件参数的不可变 JSON 快照，不写入默认字符串表示。 */
    @NotNull
    @ToString.Exclude
    private final Map<String, Object> parameters;

    /**
     * 构建流水线调用上下文，检查字段约束并保护不可变性。
     *
     * @param projectId 所属项目标识，归属和权限由业务服务校验。
     * @param runId 本次操作或流水线执行的运行标识。
     * @param inputVersionId 当前算子读取的输入数据集版本标识。
     * @param split 样本用途分区，实际隔离检查由业务运行器负责。
     * @param parameters 插件参数 JSON 对象，构造时复制而不修改调用方集合。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public PipelineContext(
            @JsonProperty("projectId") String projectId,
            @JsonProperty("runId") String runId,
            @JsonProperty("inputVersionId") String inputVersionId,
            @JsonProperty("split") DataSplit split,
            @JsonProperty("parameters") Map<String, Object> parameters) {
        this.projectId = ContractChecks.text(projectId, "projectId");
        this.runId = ContractChecks.text(runId, "runId");
        this.inputVersionId = ContractChecks.text(inputVersionId, "inputVersionId");
        this.split = ContractChecks.required(split, "split");
        this.parameters = PayloadSnapshot.snapshot(parameters);
    }
}
