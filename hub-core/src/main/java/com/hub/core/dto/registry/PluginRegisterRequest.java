package com.hub.core.dto.registry;
import lombok.*;
import jakarta.validation.constraints.*;
import com.hub.core.enums.*;
import java.util.*;
import java.time.*;

/** 选择真实目录中的插件版本。 */
@Data @NoArgsConstructor @AllArgsConstructor @Builder
public class PluginRegisterRequest {
    /** 执行服务。 */
    @NotNull
    private PluginExecutionService executionService;
    /** 类型。 */
    @NotNull
    private PluginKind kind;
    /** 稳定标识。 */
    @NotBlank @Size(max=128)
    private String pluginId;
    /** 版本。 */
    @NotBlank @Size(max=64)
    private String version;
    /** 用户选择时的目录指纹。 */
    @NotNull @Pattern(regexp="[a-f0-9]{64}")
    private String fingerprint;
}
