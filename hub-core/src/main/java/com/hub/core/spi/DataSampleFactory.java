package com.hub.core.spi;

import com.hub.core.model.DataSample;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * 样本规范化与内容指纹验证接口规范，具体算法由业务模块实现。
 */
public interface DataSampleFactory {

    /**
     * 规范化样本内容并生成新样本；已有指纹必须与内容一致，不能静默覆盖。
     *
     * @param source 待规范化的输入样本，可尚未包含指纹。
     * @return 带有正确内容指纹的新不可变样本。
     * @throws com.hub.core.exception.HubException 输入无效或已有指纹与内容不匹配时抛出。
     */
    DataSample create(@NotNull @Valid DataSample source);

    /**
     * 显式检查样本指纹是否存在且与规范化内容匹配。
     *
     * @param sample 当前输入或待验证的样本。
     * @throws com.hub.core.exception.HubException 输入无效或指纹缺失、不匹配时抛出。
     */
    void verify(@NotNull @Valid DataSample sample);
}
