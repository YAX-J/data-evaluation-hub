package com.hub.core.vo.report;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 指定套件下的被测版本排行条目。 */
@Data
@AllArgsConstructor
public class LeaderboardEntryVO {

    /** 当前排序名次。 */
    private final int rank;

    /** 被测版本标识。 */
    private final String sutId;

    /** 名称。 */
    private final String sutName;

    /** 版本。 */
    private final String version;

    /** 同一套件名称。 */
    private final String suiteName;

    /** 覆盖全部已配对样本的平均综合分。 */
    private final double score;

    /** 真实费用，未知时为空。 */
    private final BigDecimal cost;

    /** 计价币种。 */
    private final String currency;

    /** 每单位币种得分。 */
    private final Double efficiency;

    /** 该版本的最新完整评测时间。 */
    private final OffsetDateTime evaluatedAt;
}
