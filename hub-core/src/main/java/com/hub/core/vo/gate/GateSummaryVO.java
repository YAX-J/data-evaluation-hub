package com.hub.core.vo.gate;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 指定项目近 14 个 UTC 自然日的门禁审计计数。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class GateSummaryVO {

    /** 判定状态为 PASS 的次数。 */
    private long passed;

    /** PASS、WARN、FAIL 判定总次数。 */
    private long total;
}
