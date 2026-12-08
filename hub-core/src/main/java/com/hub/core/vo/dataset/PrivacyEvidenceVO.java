package com.hub.core.vo.dataset;

import com.hub.core.enums.PrivacyEvidenceKind;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 数据集版本已绑定的隐私证据摘要；没有证据时由上层返回空引用。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PrivacyEvidenceVO {

    /** 证据种类，决定其余字段的语义。 */
    private PrivacyEvidenceKind kind;

    /** 真实脱敏算子标识；仅当版本派生过自动证据时存在。 */
    private String operatorId;

    /** 真实脱敏算子版本；仅当版本派生过自动证据时存在。 */
    private String operatorVersion;

    /** 算子累计替换或安全标记数量；未知时为空，不能据此反推原始敏感值。 */
    private Long redactedCount;

    /** 产生自动证据的真实流水线任务标识；未派生自动证据时为空。 */
    private String sourceTaskId;

    /** 自动证明所绑定的真实版本内容指纹，历史自动证据与人工确认为空。 */
    private String contentHash;

    /** 人工确认的真实主体标识；仅人工确认复核后存在。 */
    private String attestedBy;

    /** 人工确认时间；仅人工确认复核后存在。 */
    private OffsetDateTime attestedAt;

    /** 本次复核或人工确认的依据，不包含原始敏感数据。 */
    private String reason;
}
