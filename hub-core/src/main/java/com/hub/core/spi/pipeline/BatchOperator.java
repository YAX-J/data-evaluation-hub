package com.hub.core.spi.pipeline;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.model.DataSample;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * 批量算子接口；输入、输出及列表元素不得为空引用，项目与分区绑定由调用方保证。
 */
public interface BatchOperator extends DataOperator {

    /**
     * 处理输入样本并返回结果列表；空列表表示无输出，输入样本不得原地修改。
     *
     * @param samples 当前授权版本与分区中的输入样本列表。
     * @param context 固定项目、任务或输入版本的调用上下文。
     * @return 非空引用的结果列表，列表元素不得为空引用。
     */
    @NotNull
    List<@NotNull @Valid DataSample> apply(@NotNull List<@NotNull @Valid DataSample> samples,
                                         @NotNull @Valid PipelineContext context);
}
