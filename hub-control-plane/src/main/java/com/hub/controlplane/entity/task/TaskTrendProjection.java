package com.hub.controlplane.entity.task;

import java.time.LocalDate;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 按 UTC 自然日聚合的任务完成与失败计数投影，只用于概览趋势查询。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskTrendProjection {

    /** 任务提交时间落入的 UTC 自然日。 */
    private LocalDate day;

    /** 当日提交且当前状态为 SUCCEEDED 的任务数。 */
    private long completed;

    /** 当日提交且当前状态为 FAILED 的任务数。 */
    private long failed;
}
