package com.hub.core.vo.task;

import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 任务公开状态，不包含领取租约或私有执行输入。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskRunVO {

    /** 任务标识。 */
    private String id;

    /** 显示名称。 */
    private String name;

    /** 任务类型。 */
    private TaskType type;

    /** 持久化任务状态。 */
    private TaskStatus status;

    /** 调度优先级，数值越大越优先。 */
    private int priority;

    /** 完成比例，范围为零到一百。 */
    private int progress;

    /** 可恢复的执行断点，不包含秘密。 */
    private Map<String, Object> checkpoint;

    /** 累计实际存储字节。 */
    private long storageBytes;

    /** 累计实际 Token 消耗。 */
    private long tokens;

    /** 累计实际费用。 */
    private BigDecimal cost;

    /** 运行中已请求取消，等待 Worker 确认。 */
    private boolean cancelRequested;

    /** 安全失败原因，不包含输入正文。 */
    private String error;

    /** 完成后生成的数据集版本标识。 */
    private String outputVersionId;

    /** 任务创建时间。 */
    private OffsetDateTime createdAt;

    /** 最近持久化时间。 */
    private OffsetDateTime updatedAt;
}
