package com.hub.core.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import lombok.Builder;
import lombok.Data;

/** Parent -> child version edge, retaining the producing operation and run for reproducibility. */
@Data
public final class LineageEdge {
    @NotBlank
    private final String projectId;
    @NotBlank
    private final String parentVersionId;
    @NotBlank
    private final String childVersionId;
    @NotBlank
    private final String operation;
    @NotBlank
    private final String runId;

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
