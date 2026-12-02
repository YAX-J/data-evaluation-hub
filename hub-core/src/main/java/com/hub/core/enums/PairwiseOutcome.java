package com.hub.core.enums;

/** 成对评测的显式胜负或复核结果。 */
public enum PairwiseOutcome {
    /** 左侧预测胜出。 */
    LEFT_WIN,

    /** 右侧预测胜出。 */
    RIGHT_WIN,

    /** 两侧持平。 */
    TIE,

    /** 结果冲突或需要人工复核。 */
    NEEDS_REVIEW
}
