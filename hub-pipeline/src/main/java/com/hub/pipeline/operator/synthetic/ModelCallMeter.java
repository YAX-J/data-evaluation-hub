package com.hub.pipeline.operator.synthetic;

/** 由当前任务租约提供的同步模型用量记录边界。 */
public interface ModelCallMeter {

    /**
     * 校验仍有预算并记录即将发出的调用，重领不得重放未知结果的调用。
     *
     * @param ceiling 此次请求用量上界。
     */
    void begin(long ceiling);

    /**
     * 报告模型响应中记录的实际累计增量。
     *
     * @param tokens 本次真实消耗。
     */
    void complete(long tokens);
}
