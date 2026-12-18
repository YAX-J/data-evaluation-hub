package com.hub.core.bo.eval;

import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 趋势查询授权范围。 */
@Data
@AllArgsConstructor
public class TrendScope {

    /** 评测。 */
    private String taskId;

    /** 被测版本。 */
    private String sutId;

    /** 创建时间。 */
    private OffsetDateTime createdAt;

    /** 最近判定。 */
    private String gateStatus;

    /** 子任务。 */
    private String child;
}
