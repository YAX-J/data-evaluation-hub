package com.hub.core.spi.pipeline;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.model.DataSample;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/**
 * 逐条算子接口；空结果表示过滤，单个或多个结果表示转换或扩展。
 */
public interface RowOperator extends DataOperator {

    /**
     * 处理输入样本并返回结果列表；空列表表示无输出，输入样本不得原地修改。
     *
     * @param sample 当前输入或待验证的样本。
     * @param context 固定项目、任务或输入版本的调用上下文。
     * @return 非空引用的结果列表，列表元素不得为空引用。
     */
    @NotNull
    List<@NotNull @Valid DataSample> apply(@NotNull @Valid DataSample sample,
                                         @NotNull @Valid PipelineContext context);
}
