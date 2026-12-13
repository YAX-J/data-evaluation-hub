package com.hub.core.bo;

import lombok.Data;

/** 控制面一次只读查询返回的单项目任务统计，不包含原始任务内容。 */
@Data
public class ProjectTaskMetrics {

    /** 当前排队和待重试任务数。 */
    private long queued;

    /** 本轮排队最长等待秒数，无等待时为零。 */
    private long oldestWaitSeconds;

    /** 运行中租约已过期的任务数。 */
    private long expiredLeases;

    /** 过去二十四小时成功或失败的任务数。 */
    private long finished;

    /** 窗口内以失败结束的任务数。 */
    private long failed;

    /** 窗口内从创建到终态的第九十五百分位秒数，无样本时为空。 */
    private Long p95DurationSeconds;

    /** 已结算推理任务逐笔超出预占的 Token 总数。 */
    private long overageTokens;

    /** 窗口内失败的难例回流导入任务数。 */
    private long feedbackFailures;
}
