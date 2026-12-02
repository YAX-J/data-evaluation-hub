package com.hub.core.spi.eval;

import com.hub.core.enums.EvalMode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * 评测插件的公共元数据接口，统一声明指标标识、版本和评测模式。
 */
public interface Evaluator {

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

    /**
     * 声明评测插件属于单点还是成对模式。
     *
     * @return 与具体评测接口一致的模式。
     */
    @NotNull
    EvalMode evalMode();
}
