package com.hub.core.enums;

/** 跨模块共享的稳定领域错误码，HTTP 状态映射由控制面负责。 */
public enum ErrorCode {
    /** 参数或字段约束不合法。 */
    INVALID_ARGUMENT,

    /** 载荷类型、结构或嵌套层级不合法。 */
    INVALID_PAYLOAD,

    /** 需要验证的内容指纹缺失或与内容不匹配。 */
    CONTENT_HASH_MISMATCH,

    /** 字段映射执行时缺少必填值。 */
    REQUIRED_FIELD_MISSING,

    /** 字段映射声明或目标配置不合法。 */
    INVALID_FIELD_MAPPING,

    /** 版本血缘关系不合法。 */
    INVALID_LINEAGE
}
