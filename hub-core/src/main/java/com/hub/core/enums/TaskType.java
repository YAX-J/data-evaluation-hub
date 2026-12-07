package com.hub.core.enums;

/** 跨服务任务类型，执行实现由相应服务拥有。 */
public enum TaskType {

    /** 数据集导入。 */
    DATASET_IMPORT,
    /** 数据集防泄漏扫描。 */
    LEAKAGE_SCAN,
    /** 数据加工。 */
    PIPELINE,
    /** 模型评测。 */
    EVALUATION,
    /** 高优先级门禁评测。 */
    GATE_EVALUATION
}
