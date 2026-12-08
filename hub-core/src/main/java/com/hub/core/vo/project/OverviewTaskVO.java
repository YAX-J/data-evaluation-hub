package com.hub.core.vo.project;

import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 项目概览中的最近任务摘要；不返回租约、冻结输入或凭证等内部控制字段。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OverviewTaskVO {

    /** 任务标识。 */
    private String id;

    /** 任务名称。 */
    private String name;

    /** 任务类型枚举名，例如 EVALUATION。 */
    private String type;

    /** 任务状态枚举名，例如 RUNNING、SUCCEEDED。 */
    private String status;

    /** 已持久化的单调进度，取值范围 0 到 100。 */
    private int progress;

    /** 任务提交时间。 */
    private OffsetDateTime createdAt;
}
