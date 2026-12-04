package com.hub.core.dto.credential;
import lombok.*;
import jakarta.validation.constraints.*;
import com.hub.core.enums.*;
import java.util.*;
import java.time.*;

/** 只写秘密，创建时修订号可省略。 */
@Data @NoArgsConstructor @AllArgsConstructor @Builder
public class CredentialWriteRequest {
    /** 凭证名称。 */
    @NotBlank @Size(max=100)
    private String name;
    /** 说明。 */
    @NotNull @Size(max=1000)
    private String description;
    /** 秘密类型。 */
    @NotNull
    private CredentialKind kind;
    /** 只写秘密值。 */
    @NotBlank @Size(max=8192) @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY) @ToString.Exclude
    private String secret;
    /** 更新时的期望修订号。 */
    @Min(0)
    private long expectedRevision;
}
