package com.hub.core.spi.eval;

import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.model.DataSample;
import com.hub.core.vo.eval.MetricScore;
import com.hub.core.vo.sut.PredictionResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * 单点评测接口，针对一个样本及其预测结果生成归一化指标得分。
 */
public interface PointwiseEvaluator extends Evaluator {

    /**
     * 根据输入样本、预测和评测上下文生成显式结果；算法由评测插件实现。
     *
     * @param sample 当前输入或待验证的样本。
     * @param prediction 与输入样本对应的预测结果。
     * @param context 固定项目、任务或输入版本的调用上下文。
     * @return 包含得分、解释或成对结论的评测结果。
     */
    @NotNull
    @Valid
    MetricScore evaluate(@NotNull @Valid DataSample sample,
                         @NotNull @Valid PredictionResult prediction,
                         @NotNull @Valid EvaluationContext context);
}
