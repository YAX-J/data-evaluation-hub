package com.hub.core.dto.registry;

import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 基于修订号重包秘密。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RevisionRequest {

    /** 期望修订号。 */
    @Min(1)
    private long expectedRevision;
}
