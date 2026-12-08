package com.hub.core.vo.eval;

import java.time.OffsetDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 只包含题面和匿名回答，永远不携带 SUT 或评分元数据。 */
@Data
@AllArgsConstructor
public class ArenaPairVO {

    /** 独立随机任务标识。 */
    private String id;

    /** 已脱除模型标识的题面。 */
    private String prompt;

    /** 当前评审员看到的左侧回答。 */
    private String left;

    /** 当前评审员看到的右侧回答。 */
    private String right;

    /** 可评分的公开维度。 */
    private List<String> dimensions;

    /** 投票截止时间。 */
    private OffsetDateTime expiresAt;
}
