package com.hub.core.enums;

/** 门禁基线解析方式。 */
public enum BaselineMode {
    /** 固定任务。 */
    STATIC_TASK,

    /** 同套件最近放行的全量发布任务。 */
    LAST_PASSED_RELEASE
}
