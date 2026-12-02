package com.hub.core.spi.eval;

import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.model.DataSample;
import com.hub.core.vo.eval.PairwiseResult;
import com.hub.core.vo.sut.PredictionResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * 成对评测接口，针对同一样本的左右预测输出给出结果；位置消偏由评测引擎执行。
 */
public interface PairwiseEvaluator extends Evaluator {

    /**
     * 根据输入样本、预测和评测上下文生成显式结果；算法由评测插件实现。
     *
     * @param sample 当前输入或待验证的样本。
     * @param left 左侧待比较的预测结果。
     * @param right 右侧待比较的预测结果。
     * @param context 固定项目、任务或输入版本的调用上下文。
     * @return 包含得分、解释或成对结论的评测结果。
     */
    @NotNull
    @Valid
    PairwiseResult evaluate(@NotNull @Valid DataSample sample,
                            @NotNull @Valid PredictionResult left,
                            @NotNull @Valid PredictionResult right,
                            @NotNull @Valid EvaluationContext context);
}
