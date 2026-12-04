package com.hub.core.enums;

/** 评测插件声明的执行模式。 */
public enum EvalMode {

    /** 单点评测一个预测结果。 */
    POINTWISE,
    /** 成对比较同一样本的两个预测结果。 */
    PAIRWISE
}
