package com.hub.core.spi.pipeline;

import com.hub.core.vo.task.TaskLeaseVO;

/** 流水线执行后端契约；本地、Spark 或 Flink 实现均须遵守同一租约及不可变输入规则。 */
public interface PipelineExecutionAdapter {

    /**
     * 返回配置选择的唯一后端标识。
     *
     * @return 稳定后端标识。
     */
    String id();

    /**
     * 执行真实领取任务并按当前租约回报，严禁将受控外的代码作为任务执行。
     *
     * @param lease 控制面领取的真实项目任务与随机租约。
     */
    void execute(TaskLeaseVO lease);
}
