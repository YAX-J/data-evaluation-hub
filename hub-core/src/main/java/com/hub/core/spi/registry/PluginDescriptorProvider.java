package com.hub.core.spi.registry;

import com.hub.core.contract.registry.PluginDescriptor;

/** 受信插件在原有执行 SPI 之外声明注册元信息，不改变执行接口。 */
public interface PluginDescriptorProvider {

    /**
     * 返回当前实现的版本化配置契约。
     *
     * @return 不含秘密或运行状态的元信息。
     */
    PluginDescriptor descriptor();
}
