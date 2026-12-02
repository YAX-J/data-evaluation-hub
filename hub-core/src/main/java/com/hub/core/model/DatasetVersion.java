package com.hub.core.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.util.List;
import lombok.Builder;
import lombok.Data;

/** Published snapshot metadata. Tenant/resource authorization is performed by the owning service. */
@Data
public final class DatasetVersion {
    @NotBlank
    private final String versionId;
    @NotBlank
    private final String projectId;
    @NotBlank
    private final String datasetId;
    @NotBlank
    private final String version;
    @NotBlank
    @Pattern(regexp = "[0-9a-f]{64}")
    private final String contentHash;
    @NotNull
    private final URI storageUri;
    @NotBlank
    private final String schemaJson;
    @NotNull
    private final List<@NotBlank String> parentVersionIds;

    @Builder
    @JsonCreator
    public DatasetVersion(@JsonProperty("versionId") String versionId,
                          @JsonProperty("projectId") String projectId,
                          @JsonProperty("datasetId") String datasetId,
                          @JsonProperty("version") String version,
                          @JsonProperty("contentHash") String contentHash,
                          @JsonProperty("storageUri") URI storageUri,
                          @JsonProperty("schemaJson") String schemaJson,
                          @JsonProperty("parentVersionIds") List<String> parentVersionIds) {
        this.versionId = ContractChecks.text(versionId, "versionId");
        this.projectId = ContractChecks.text(projectId, "projectId");
        this.datasetId = ContractChecks.text(datasetId, "datasetId");
        this.version = ContractChecks.text(version, "version");
        this.contentHash = ContractChecks.hash(contentHash);
        this.storageUri = ContractChecks.required(storageUri, "storageUri");
        this.schemaJson = ContractChecks.text(schemaJson, "schemaJson");
        this.parentVersionIds = ContractChecks.strings(parentVersionIds, "parentVersionIds");
    }
}
