package com.hub.core.dto.registry;
import lombok.*;
import jakarta.validation.constraints.*;
import com.hub.core.enums.*;
import java.util.*;
import java.time.*;

/** 待校验配置，不执行插件。 */
@Data @NoArgsConstructor @AllArgsConstructor @Builder
public class PluginValidateRequest {
    /** 待校验配置。 */
    @NotNull @com.fasterxml.jackson.annotation.JsonProperty(access=com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY) @ToString.Exclude
    private Map<String,Object> parameters;
}
