package com.hub.core.vo.registry;
import lombok.*;
import jakarta.validation.constraints.*;
import com.hub.core.enums.*;
import java.util.*;
import java.time.*;

/** 真实执行服务的插件目录项。 */
@Data @NoArgsConstructor @AllArgsConstructor @Builder
public class PluginCatalogEntryVO {
    /** 执行服务。 */

    private PluginExecutionService executionService;
    /** 不可变元信息。 */

    private com.hub.core.contract.registry.PluginDescriptor descriptor;
    /** 元信息指纹。 */

    private String fingerprint;
}
