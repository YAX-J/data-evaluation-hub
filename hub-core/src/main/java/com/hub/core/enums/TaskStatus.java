package com.hub.core.enums;

/** 持久化任务状态，仅声明状态名称，不在 core 执行状态机。 */
public enum TaskStatus {

    /** 已入队。 */
    QUEUED,
    /** 等待执行。 */
    PENDING,
    /** 执行中。 */
    RUNNING,
    /** 已暂停。 */
    PAUSED,
    /** 已成功。 */
    SUCCEEDED,
    /** 已失败。 */
    FAILED,
    /** 已取消。 */
    CANCELLED
}
