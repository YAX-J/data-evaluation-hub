package com.hub.pipeline.operator.synthetic;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.pipeline.RowOperator;
import java.util.List;

/** 需要租约和预算才能执行的逐条算子。 */
public interface MeteredRowOperator extends RowOperator {

    /** {@inheritDoc} */
    @Override
    default List<DataSample> apply(DataSample sample, PipelineContext context) {
        throw new HubException(ErrorCode.INVALID_ARGUMENT, "模型算子需要已预占预算的正式运行");
    }

    /**
     * 对单条输入使用当前运行的计量边界处理。
     *
     * @param sample 不可变输入。
     * @param context 已授权运行上下文。
     * @param meter 当前租约的调用计量。
     * @return 已校验输出。
     */
    List<DataSample> apply(
            DataSample sample,
            PipelineContext context,
            ModelCallMeter meter);
}
