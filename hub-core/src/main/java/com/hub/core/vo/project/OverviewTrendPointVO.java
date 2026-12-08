package com.hub.core.vo.project;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单个 UTC 自然日的任务完成与失败计数，没有任务时两个计数均为 0。
 *
 * <p>统计按任务提交时间落入的 UTC 自然日分组，计数取当前持久化状态，因此任务跨日完成时仍计入提交日。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OverviewTrendPointVO {

    /** UTC 自然日，格式固定为 yyyy-MM-dd。 */
    private String date;

    /** 当日提交且当前状态为 SUCCEEDED 的任务数。 */
    private long completed;

    /** 当日提交且当前状态为 FAILED 的任务数。 */
    private long failed;
}
