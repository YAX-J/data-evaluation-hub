package com.hub.core.spi.pipeline;

import jakarta.validation.constraints.NotBlank;

/**
 * 逐条和批量算子的公共元数据接口，统一声明插件标识与版本。
 */
public interface DataOperator {

    /**
     * 声明算子或评测插件的稳定标识。
     *
     * @return 非空白插件标识。
     */
    @NotBlank
    String id();

    /**
     * 声明插件版本，供任务快照固定实现。
     *
     * @return 非空白版本名称。
     */
    @NotBlank
    String version();
}
