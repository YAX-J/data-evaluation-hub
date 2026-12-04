package com.hub.core.dto.credential;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonProperty.Access;
import com.hub.core.enums.CredentialKind;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 只写秘密，创建时修订号可省略。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CredentialWriteRequest {

    /** 凭证名称。 */
    @NotBlank
    @Size(max = 100)
    private String name;

    /** 说明。 */
    @NotNull
    @Size(max = 1000)
    private String description;

    /** 秘密类型。 */
    @NotNull
    private CredentialKind kind;

    /** 只写秘密值。 */
    @NotBlank
    @Size(max = 8192)
    @JsonProperty(access = Access.WRITE_ONLY)
    @ToString.Exclude
    private String secret;

    /** 更新时的期望修订号。 */
    @Min(0)
    private long expectedRevision;
}
