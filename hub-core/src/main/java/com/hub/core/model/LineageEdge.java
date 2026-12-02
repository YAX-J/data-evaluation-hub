package com.hub.core.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import lombok.Builder;
import lombok.Data;

/**
 * 父版本到子版本的血缘声明，保留生产操作及运行标识；关系合法性由控制面判断。
 */
@Data
public final class LineageEdge {

    /** 所属项目标识，归属和权限由业务服务校验。 */
    @NotBlank
    private final String projectId;

    /** 血缘边的来源父版本标识。 */
    @NotBlank
    private final String parentVersionId;

    /** 血缘边产生的子版本标识。 */
    @NotBlank
    private final String childVersionId;

    /** 产生子版本的操作及其版本，例如 normalize@1。 */
    @NotBlank
    private final String operation;

    /** 本次操作或流水线执行的运行标识。 */
    @NotBlank
    private final String runId;

    /**
     * 构建父版本到子版本的血缘声明，检查字段约束并保护不可变性。
     *
     * @param projectId 所属项目标识，归属和权限由业务服务校验。
     * @param parentVersionId 血缘边的来源父版本标识。
     * @param childVersionId 血缘边产生的子版本标识。
     * @param operation 产生子版本的操作及其版本，例如 normalize@1。
     * @param runId 本次操作或流水线执行的运行标识。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public LineageEdge(@JsonProperty("projectId") String projectId,
                       @JsonProperty("parentVersionId") String parentVersionId,
                       @JsonProperty("childVersionId") String childVersionId,
                       @JsonProperty("operation") String operation,
                       @JsonProperty("runId") String runId) {
        this.projectId = ContractChecks.text(projectId, "projectId");
        this.parentVersionId = ContractChecks.text(parentVersionId, "parentVersionId");
        this.childVersionId = ContractChecks.text(childVersionId, "childVersionId");
        this.operation = ContractChecks.text(operation, "operation");
        this.runId = ContractChecks.text(runId, "runId");
    }
}
