package com.hub.core.vo.eval;

import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 管理员可见的匿名盲测队列元数据。 */
@Data
@AllArgsConstructor
public class ArenaQueueItemVO {

    /** 匿名工作项标识。 */
    private String id;

    /** OPEN、REVIEW 或 CLOSED。 */
    private String state;

    /** 已收到的实际独立票数。 */
    private long votes;

    /** 截止时间。 */
    private OffsetDateTime expiresAt;
}
