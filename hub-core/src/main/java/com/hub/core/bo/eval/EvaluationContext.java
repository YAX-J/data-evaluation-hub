package com.hub.core.bo.eval;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import com.hub.core.util.PayloadSnapshot;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;

/** 评测调用上下文，固定项目、评测任务、套件版本及插件参数。 */
@Data
public final class EvaluationContext {

    /** 所属项目标识，归属和权限由业务服务校验。 */
    @NotBlank
    private final String projectId;

    /** 本次评测任务标识。 */
    @NotBlank
    private final String evalTaskId;

    /** 本次评测固定使用的套件版本。 */
    @NotBlank
    private final String suiteVersion;

    /** 插件参数的不可变 JSON 快照，不写入默认字符串表示。 */
    @NotNull
    @ToString.Exclude
    private final Map<String, Object> parameters;

    /**
     * 构建评测调用上下文，检查字段约束并保护不可变性。
     *
     * @param projectId 所属项目标识，归属和权限由业务服务校验。
     * @param evalTaskId 本次评测任务标识。
     * @param suiteVersion 本次评测固定使用的套件版本。
     * @param parameters 插件参数 JSON 对象，构造时复制而不修改调用方集合。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public EvaluationContext(
            @JsonProperty("projectId") String projectId,
            @JsonProperty("evalTaskId") String evalTaskId,
            @JsonProperty("suiteVersion") String suiteVersion,
            @JsonProperty("parameters") Map<String, Object> parameters) {
        this.projectId = ContractChecks.text(projectId, "projectId");
        this.evalTaskId = ContractChecks.text(evalTaskId, "evalTaskId");
        this.suiteVersion = ContractChecks.text(suiteVersion, "suiteVersion");
        this.parameters = PayloadSnapshot.snapshot(parameters);
    }
}
