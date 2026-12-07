package com.hub.controlplane.entity.task;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 持久化任务的本服务实体，JSON 与公共状态转换在 converter 完成。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "async_tasks", autoResultMap = true)
public class TaskEntity {

    /** 业务生成的任务标识。 */
    @TableId(value = "task_id", type = IdType.INPUT)
    private String id;

    /** 任务所属项目。 */
    private String projectId;

    /** 任务原始主体。 */
    private String createdBy;

    /** 任务显示名称。 */
    private String name;

    /** 任务类型名称。 */
    private String type;

    /** 任务状态名称。 */
    private String status;

    /** 队列优先级。 */
    private int priority;

    /** 主体作用域提交键。 */
    private String idempotencyKey;

    /** 冻结输入摘要。 */
    private String requestHash;

    /** 冻结输入 JSONB 文本。 */
    private String payload;

    /** 有界断点 JSONB 文本。 */
    private String checkpoint;

    /** 唯一预算预占。 */
    private String quotaReservationId;

    /** 单调进度。 */
    private int progress;

    /** 累计真实存储字节。 */
    private long actualStorageBytes;

    /** 累计真实 Token。 */
    private long actualTokens;

    /** 累计真实成本。 */
    private BigDecimal cost;

    /** 持久化取消请求。 */
    private boolean cancelRequested;

    /** 当前领取实例。 */
    private String workerId;

    /** 随机租约摘要。 */
    private String leaseHash;

    /** 租约到期时间。 */
    private OffsetDateTime leaseUntil;

    /** 递增领取代次。 */
    private int attempt;

    /** 安全错误码。 */
    private String error;

    /** 实际产出版本。 */
    private String outputVersionId;

    /** 任务提交时间。 */
    private OffsetDateTime createdAt;

    /** 最后观测时间。 */
    private OffsetDateTime updatedAt;
}
