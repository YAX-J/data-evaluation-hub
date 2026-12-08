package com.hub.core.vo.gate;

import com.hub.core.enums.GateStatus;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 可公开读取的不可变门禁审计记录。 */
@Data
@AllArgsConstructor
public class GateAuditVO {

    /** 执行 ID。 */
    private final String id;
    /** 策略 ID。 */
    private final String policyId;
    /** 候选评测。 */
    private final String taskId;
    /** 候选被测版本。 */
    private final String sutId;
    /** 本次引用的基线评测。 */
    private final String baselineTaskId;
    /** 总判定。 */
    private final GateStatus status;
    /** 判定时间。 */
    private final OffsetDateTime evaluatedAt;
    /** 安全的逐条结论摘要。 */
    private final List<String> reasons;
    /** 结构化规则明细。 */
    private final List<GateRuleResult> ruleResults;
    /** 影响红线的代表性样本标识。 */
    private final List<String> badcaseSampleIds;
    /** 审计提交 SHA。 */
    private final String commitSha;
    /** 审计合并请求编号。 */
    private final String mrId;
    /** 审计流水线链接。 */
    private final String pipelineUrl;
}
