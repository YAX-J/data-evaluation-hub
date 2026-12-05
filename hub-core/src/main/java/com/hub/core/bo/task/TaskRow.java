package com.hub.core.bo.task;

import com.hub.core.vo.task.TaskRunVO;
import java.time.OffsetDateTime;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 任务持久化载体，仅用于控制面服务内部协作。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskRow {

    /** 公开状态。 */
    private TaskRunVO view;

    /** 租户标识。 */
    private String projectId;

    /** 提交者标识。 */
    private String createdBy;

    /** 提交幂等键。 */
    private String idempotencyKey;

    /** 规范化请求摘要。 */
    private String requestHash;

    /** 任务唯一绑定的资源预占。 */
    private String quotaReservationId;

    /** 受控任务输入。 */
    @ToString.Exclude
    private Map<String, Object> payload;

    /** 当前领取者。 */
    private String workerId;

    /** 随机租约摘要。 */
    @ToString.Exclude
    private String leaseHash;

    /** 租约失效时间。 */
    private OffsetDateTime leaseUntil;

    /** 递增领取代次。 */
    private int attempt;
}
