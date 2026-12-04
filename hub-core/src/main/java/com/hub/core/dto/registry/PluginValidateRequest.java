package com.hub.core.dto.registry;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonProperty.Access;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 待校验配置，不执行插件。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PluginValidateRequest {

    /** 待校验配置。 */
    @NotNull
    @JsonProperty(access = Access.WRITE_ONLY)
    @ToString.Exclude
    private Map<String, Object> parameters;
}
