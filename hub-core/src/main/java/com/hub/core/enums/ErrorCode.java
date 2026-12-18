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
    INVALID_LINEAGE,
    /** 当前请求没有有效会话。 */
    UNAUTHENTICATED,
    /** 当前主体缺少项目或组织操作权限。 */
    FORBIDDEN,
    /** 请求的资源不存在。 */
    NOT_FOUND,
    /** 并发修改、最后管理员保护或幂等内容不一致。 */
    CONFLICT,

    /** 固定数据版本缺少可用的隐私证据。 */
    PRIVACY_EVIDENCE_REQUIRED,

    /** 数据版本尚未完成导入、发布或隐私审核。 */
    DATASET_VERSION_NOT_READY,

    /** 评测数据为空或含训练分区。 */
    EVALUATION_SPLIT_INVALID,

    /** 被测对象不支持所需推理模式。 */
    SUT_CAPABILITY_MISMATCH,

    /** 防泄漏扫描缺失、未通过或与当前训练基线、策略不符。 */
    LEAKAGE_SCAN_REQUIRED,

    /** 项目配额不足，禁止继续预占资源。 */
    QUOTA_EXCEEDED,
    /** 登录尝试过于频繁。 */
    RATE_LIMITED,
    /** 持久化或授权依赖不可用，拒绝降级放行。 */
    SERVICE_UNAVAILABLE
}
