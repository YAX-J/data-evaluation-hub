package com.hub.core.vo.report;

import java.time.OffsetDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 项目评测任务的多维报告。 */
@Data
@AllArgsConstructor
public class EvalReportVO {

    /** 聚合任务。 */
    private final String taskId;

    /** 任务名称。 */
    private final String name;

    /** 查询时刻。 */
    private final OffsetDateTime generatedAt;

    /** 按指标分组的最新结果。 */
    private final List<ReportMetricVO> metrics;

    /** 推理使用量及成本。 */
    private final ReportUsageVO usage;
}
