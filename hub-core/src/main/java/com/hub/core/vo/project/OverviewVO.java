package com.hub.core.vo.project;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.List;
import lombok.Builder;
import lombok.Data;

/**
 * 项目概览只读视图，近期父级评测通过评测服务获取。
 *
 * <p>统计口径：数据集数量取项目内全部数据集；样本数只汇总已发布版本的 sample_count，同一数据集存在多个已发布版本时
 * 会重复累计；版本数包含草稿。门禁通过率依据评测服务的项目审计记录。
 */
@Data
public final class OverviewVO {

    /** 项目内数据集数量。 */
    private final long datasetCount;

    /** 项目内已发布版本的样本数合计；同一数据集多个已发布版本会累计。 */
    private final long sampleCount;

    /** 项目内版本总数，包含草稿版本。 */
    private final long versionCount;

    /** 状态为 QUEUED、PENDING、RUNNING 或 PAUSED 的任务数。 */
    private final long runningTaskCount;

    /** 状态为 SUCCEEDED 的任务数。 */
    private final long completedTaskCount;

    /** 近 14 个 UTC 自然日内通过判定占比，无可计算结果时为空。 */
    private final BigDecimal gatePassRate;

    /** 评测服务是否返回门禁统计。 */
    private final boolean gateStatsAvailable;

    /** 可用统计窗口内的判定次数。 */
    private final long gateDecisionCount;

    /** 最近 10 个父级评测运行，按提交时间倒序。 */
    private final List<OverviewTaskVO> recentTasks;

    /** 近期评测数据源是否成功返回。 */
    private final boolean recentTasksAvailable;

    /** 最近 10 条项目审计事件，按记录时间倒序。 */
    private final List<OverviewActivityVO> activities;

    /** 最近 14 天（含今天，UTC 日期）按天统计的完成与失败数。 */
    private final List<OverviewTrendPointVO> trend;

    /**
     * 创建只读概览视图，并在构造入口复制集合以保持不可变。
     *
     * <p>空集合按空数组处理，计数没有数据时为 0。
     *
     * @param datasetCount 项目内数据集数量。
     * @param sampleCount 已发布版本样本数合计。
     * @param versionCount 版本总数，包含草稿。
     * @param runningTaskCount 在途任务数。
     * @param completedTaskCount 成功任务数。
     * @param gatePassRate 门禁通过率。
     * @param gateStatsAvailable 是否成功取得门禁数据。
     * @param gateDecisionCount 统计窗口内的判定次数。
     * @param recentTasks 最近评测任务。
     * @param recentTasksAvailable 近期评测接口是否可用。
     * @param activities 最近项目审计事件。
     * @param trend 最近 14 天的任务趋势。
     */
    @JsonCreator
    @Builder
    public OverviewVO(
            @JsonProperty("datasetCount") long datasetCount,
            @JsonProperty("sampleCount") long sampleCount,
            @JsonProperty("versionCount") long versionCount,
            @JsonProperty("runningTaskCount") long runningTaskCount,
            @JsonProperty("completedTaskCount") long completedTaskCount,
            @JsonProperty("gatePassRate") BigDecimal gatePassRate,
            @JsonProperty("gateStatsAvailable") boolean gateStatsAvailable,
            @JsonProperty("gateDecisionCount") long gateDecisionCount,
            @JsonProperty("recentTasks") List<OverviewTaskVO> recentTasks,
            @JsonProperty("recentTasksAvailable") boolean recentTasksAvailable,
            @JsonProperty("activities") List<OverviewActivityVO> activities,
            @JsonProperty("trend") List<OverviewTrendPointVO> trend) {
        this.datasetCount = datasetCount;
        this.sampleCount = sampleCount;
        this.versionCount = versionCount;
        this.runningTaskCount = runningTaskCount;
        this.completedTaskCount = completedTaskCount;
        this.gatePassRate = gatePassRate;
        this.gateStatsAvailable = gateStatsAvailable;
        this.gateDecisionCount = gateDecisionCount;
        this.recentTasks = recentTasks == null ? List.of() : List.copyOf(recentTasks);
        this.recentTasksAvailable = recentTasksAvailable;
        this.activities = activities == null ? List.of() : List.copyOf(activities);
        this.trend = trend == null ? List.of() : List.copyOf(trend);
    }
}
