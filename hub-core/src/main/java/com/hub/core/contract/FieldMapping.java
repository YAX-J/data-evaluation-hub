package com.hub.core.contract;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Set;
import lombok.Builder;
import lombok.Data;

/** sourcePath is an RFC 6901 JSON Pointer; the empty pointer selects the entire payload. */
@Data
public final class FieldMapping {
    private static final Set<String> TARGETS = Set.of("prompt", "reference", "context", "label");
    @NotNull
    private final String sourcePath;
    @NotBlank
    @Pattern(regexp = "prompt|reference|context|label")
    private final String targetField;
    private final boolean required;

    @Builder
    @JsonCreator
    public FieldMapping(@JsonProperty("sourcePath") String sourcePath,
                        @JsonProperty("targetField") String targetField,
                        @JsonProperty("required") boolean required) {
        if (sourcePath == null || (!sourcePath.isEmpty() && !sourcePath.startsWith("/"))) {
            throw invalid("sourcePath must be a JSON Pointer with valid ~0/~1 escapes");
        }
        for (int index = 0; index < sourcePath.length(); index++) {
            if (sourcePath.charAt(index) == '~') {
                if (++index == sourcePath.length()
                        || (sourcePath.charAt(index) != '0' && sourcePath.charAt(index) != '1')) {
                    throw invalid("sourcePath must be a JSON Pointer with valid ~0/~1 escapes");
                }
            }
        }
        if (!TARGETS.contains(targetField == null ? "" : targetField)) {
            throw invalid("targetField must be prompt, reference, context or label");
        }
        this.sourcePath = sourcePath;
        this.targetField = targetField;
        this.required = required;
    }

    private static HubException invalid(String message) {
        return new HubException(ErrorCode.INVALID_FIELD_MAPPING, message);
    }
}
