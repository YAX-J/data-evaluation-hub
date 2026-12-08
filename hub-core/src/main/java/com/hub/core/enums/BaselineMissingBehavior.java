package com.hub.core.enums;

/** 门禁相对回归缺少可用基线时的策略。 */
public enum BaselineMissingBehavior {

    /** 保留其他规则的结论，同时标记回归无法比较。 */
    ABSOLUTE_ONLY_WITH_WARNING,

    /** 将无法比较的回归视为阻断。 */
    BLOCK
}
