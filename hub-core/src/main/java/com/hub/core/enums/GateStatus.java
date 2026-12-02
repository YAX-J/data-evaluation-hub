package com.hub.core.enums;

/** 业务门禁引擎提供的规则或整体判定状态。 */
public enum GateStatus {
    /** 校验通过。 */
    PASS,

    /** 校验失败。 */
    FAIL,

    /** 存在需关注的告警或不可比较情况。 */
    WARN
}
