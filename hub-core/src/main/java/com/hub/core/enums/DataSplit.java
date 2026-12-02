package com.hub.core.enums;

/** 样本用途分区；训练和评测数据的隔离由业务运行器保证。 */
public enum DataSplit {
    /** 训练数据分区。 */
    TRAIN,

    /** 常规评测数据分区。 */
    EVAL,

    /** 经过高可信确认的黄金评测数据分区。 */
    GOLD
}
