package com.hub.core.dto.registry;
import lombok.*;
import jakarta.validation.constraints.*;
import com.hub.core.enums.*;
import java.util.*;
import java.time.*;

/** 基于修订号修改启停状态。 */
@Data @NoArgsConstructor @AllArgsConstructor @Builder
public class ResourceStatusRequest {
    /** 状态。 */
    @NotNull
    private ManagedStatus status;
    /** 期望修订号。 */
    @Min(1)
    private long expectedRevision;
}
