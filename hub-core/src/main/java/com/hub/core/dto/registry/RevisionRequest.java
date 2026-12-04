package com.hub.core.dto.registry;
import lombok.*;
import jakarta.validation.constraints.*;
import com.hub.core.enums.*;
import java.util.*;
import java.time.*;

/** 基于修订号重包秘密。 */
@Data @NoArgsConstructor @AllArgsConstructor @Builder
public class RevisionRequest {
    /** 期望修订号。 */
    @Min(1)
    private long expectedRevision;
}
