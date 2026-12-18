package com.hub.core.enums;

/** 冻结答案的受限提取方式。 */
public enum AnswerExtractor {
    /** 原样。 */
    PASSTHROUGH,

    /** 线性正则捕获组。 */
    REGEX,

    /** 受限字段路径。 */
    JSON_PATH,

    /** 代码块。 */
    CODE_FENCE,

    /** 有序文档编号。 */
    LIST_ID
}
