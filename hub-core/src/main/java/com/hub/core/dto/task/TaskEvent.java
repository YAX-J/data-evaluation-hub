package com.hub.core.dto.task;

import com.hub.core.enums.TaskStatus;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 面向 Kafka 的持久化任务状态事件契约，不包含样本载荷或凭证。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskEvent {

    /** 幂等事件标识。 */
    private String eventId;

    /** 项目标识。 */
    private String projectId;

    /** 任务标识。 */
    private String taskId;

    /** 状态快照。 */
    private TaskStatus status;

    /** 领取代次。 */
    private int attempt;

    /** 事件时间。 */
    private OffsetDateTime occurredAt;
}
