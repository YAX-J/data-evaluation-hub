package com.hub.core.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.util.ContractChecks;
import com.hub.core.util.PayloadSnapshot;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.Data;

/** Immutable sample data. A null fingerprint denotes an input draft awaiting DataSampleFactory. */
@Data
public final class DataSample {
    @NotBlank
    private final String sampleId;
    @NotNull
    private final Modality modality;
    @NotNull
    private final DataSplit split;
    @NotNull
    private final List<@NotBlank String> sourceLineage;
    @NotNull
    private final List<@NotBlank String> tags;
    @NotNull
    private final Map<String, Object> payload;
    @Pattern(regexp = "[0-9a-f]{64}")
    private final String contentHash;

    @Builder
    @JsonCreator
    public DataSample(@JsonProperty("sampleId") String sampleId,
                      @JsonProperty("modality") Modality modality,
                      @JsonProperty("split") DataSplit split,
                      @JsonProperty("sourceLineage") List<String> sourceLineage,
                      @JsonProperty("tags") List<String> tags,
                      @JsonProperty("payload") Map<String, Object> payload,
                      @JsonProperty("contentHash") String contentHash) {
        this.sampleId = ContractChecks.text(sampleId, "sampleId");
        this.modality = ContractChecks.required(modality, "modality");
        this.split = ContractChecks.required(split, "split");
        this.sourceLineage = ContractChecks.strings(sourceLineage, "sourceLineage");
        this.tags = ContractChecks.strings(tags, "tags");
        this.payload = PayloadSnapshot.snapshot(payload);
        this.contentHash = contentHash == null ? null : ContractChecks.hash(contentHash);
    }

    public DataSample(String sampleId, Modality modality, DataSplit split, List<String> sourceLineage,
                      List<String> tags, Map<String, Object> payload) {
        this(sampleId, modality, split, sourceLineage, tags, payload, null);
    }
}
