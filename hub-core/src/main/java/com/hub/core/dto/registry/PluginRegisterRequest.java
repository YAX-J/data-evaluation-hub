package com.hub.core.dto.registry;

import com.hub.core.enums.PluginExecutionService;
import com.hub.core.enums.PluginKind;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 选择真实目录中的插件版本。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PluginRegisterRequest {

    /** 执行服务。 */
    @NotNull
    private PluginExecutionService executionService;

    /** 类型。 */
    @NotNull
    private PluginKind kind;

    /** 稳定标识。 */
    @NotBlank
    @Size(max = 128)
    private String pluginId;

    /** 版本。 */
    @NotBlank
    @Size(max = 64)
    private String version;

    /** 用户选择时的目录指纹。 */
    @NotNull
    @Pattern(regexp = "[a-f0-9]{64}")
    private String fingerprint;
}
