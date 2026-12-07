package com.hub.pipeline.operator;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.model.DataSample;
import com.hub.core.spi.pipeline.BatchOperator;
import java.util.List;

/** 支持由执行器按节点保存跨批次状态的批量算子。 */
public interface StatefulOperator extends BatchOperator {

    /** {@inheritDoc} */
    @Override
    default List<DataSample> apply(List<DataSample> samples, PipelineContext context) {
        return apply(samples, context, new OperatorState());
    }

    /**
     * 执行批次并记录与输入偏移一起提交的变更。
     *
     * @param samples 有界输入。
     * @param context 当前分区和冻结配置。
     * @param state 当前节点专用状态。
     * @return 保留原顺序的输出。
     */
    List<DataSample> apply(
            List<DataSample> samples,
            PipelineContext context,
            OperatorState state);
}
