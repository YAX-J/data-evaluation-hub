package com.hub.core.vo.gate;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.GateStatus;
import com.hub.core.util.ContractChecks;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import lombok.Builder;
import lombok.Data;

/** 绑定项目与评测任务的门禁执行结果，保存业务引擎给出的总状态和逐条明细。 */
@Data
public final class GateExecutionResult {

    /** 所属项目标识，归属和权限由业务服务校验。 */
    @NotBlank
    private final String projectId;

    /** 本次评测任务标识。 */
    @NotBlank
    private final String evalTaskId;

    /** 业务引擎提供的门禁或单条规则状态。 */
    @NotNull
    private final GateStatus status;

    /** 非空且不可修改的逐条规则判定明细。 */
    @NotEmpty
    @Valid
    private final List<@NotNull GateRuleResult> ruleResults;

    /**
     * 构建绑定项目与评测任务的门禁执行结果，检查字段约束并保护不可变性。
     *
     * @param projectId 所属项目标识，归属和权限由业务服务校验。
     * @param evalTaskId 本次评测任务标识。
     * @param status 业务引擎提供的门禁或单条规则状态。
     * @param ruleResults 非空且不可修改的逐条规则判定明细。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public GateExecutionResult(
            @JsonProperty("projectId") String projectId,
            @JsonProperty("evalTaskId") String evalTaskId,
            @JsonProperty("status") GateStatus status,
            @JsonProperty("ruleResults") List<GateRuleResult> ruleResults) {
        this.projectId = ContractChecks.text(projectId, "projectId");
        this.evalTaskId = ContractChecks.text(evalTaskId, "evalTaskId");
        this.status = ContractChecks.required(status, "status");
        this.ruleResults = ContractChecks.nonEmptyElements(ruleResults, "ruleResults");
    }
}
