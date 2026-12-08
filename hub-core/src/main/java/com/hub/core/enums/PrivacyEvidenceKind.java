package com.hub.core.enums;

/**
 * 数据集版本隐私复核所绑定的证据种类。
 *
 * <p>证据必须来自服务端可核验的事实，前端或审核请求不能自行声明自动检测结果。
 */
public enum PrivacyEvidenceKind {

    /** 由真实脱敏算子执行产出，控制面从已落库的样本标记与冻结算子引用派生。 */
    OPERATOR_REDACTION,

    /** 管理员结构化人工确认该版本不含 PII 敏感字段，必须携带确认标记与理由留痕。 */
    MANUAL_ATTESTATION
}
