package com.hub.core.vo.registry;

import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.PluginExecutionService;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 真实执行服务的插件目录项。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PluginCatalogEntryVO {

    /** 执行服务。 */
    private PluginExecutionService executionService;

    /** 不可变元信息。 */
    private PluginDescriptor descriptor;

    /** 元信息指纹。 */
    private String fingerprint;
}
