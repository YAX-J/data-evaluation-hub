package com.hub.core.contract;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.util.ContractChecks;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import lombok.Builder;
import lombok.Data;

/** Immutable mapping declaration; implementations of DataContractMapper execute it. */
@Data
public final class DataContract {
    @NotBlank
    private final String name;
    @NotBlank
    private final String version;
    @NotEmpty
    @Valid
    private final List<@NotNull FieldMapping> fieldMappings;

    @Builder
    @JsonCreator
    public DataContract(@JsonProperty("name") String name,
                        @JsonProperty("version") String version,
                        @JsonProperty("fieldMappings") List<FieldMapping> fieldMappings) {
        this.name = ContractChecks.text(name, "name");
        this.version = ContractChecks.text(version, "version");
        ContractChecks.required(fieldMappings, "fieldMappings");
        if (fieldMappings.isEmpty()) {
            throw new HubException(ErrorCode.INVALID_FIELD_MAPPING, "At least one field mapping is required");
        }
        for (FieldMapping mapping : fieldMappings) {
            ContractChecks.required(mapping, "fieldMapping");
        }
        this.fieldMappings = List.copyOf(fieldMappings);
    }
}
