package com.hub.core.vo.project;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.bo.ProjectTaskMetrics;
import java.math.BigDecimal;
import java.util.List;
import lombok.Builder;
import lombok.Data;
import lombok.Singular;

/** 项目管理员的实时运维快照，窗口统计与当前积压分别读取。 */
@Data
public final class ProjectOperationsVO {

    /** 当前队列与近二十四小时终态统计。 */
    private final ProjectTaskMetrics tasks;

    /** 失败比例，无成功或失败任务时为空。 */
    private final BigDecimal failureRate;

    /** 等待投递到分析库的最新修订数，无法观测时为空。 */
    private final Long pendingAnalytics;

    /** 本次采样命中的告警码，构建时生成只读列表。 */
    private final List<String> alerts;

    /**
     * 构建单次采样结果，固定告警列表。
     *
     * @param tasks 项目任务指标。
     * @param failureRate 失败率。
     * @param pendingAnalytics 待投递修订数。
     * @param alerts 采样命中的告警码。
     */
    @Builder
    @JsonCreator
    public ProjectOperationsVO(
            @JsonProperty("tasks") ProjectTaskMetrics tasks,
            @JsonProperty("failureRate") BigDecimal failureRate,
            @JsonProperty("pendingAnalytics") Long pendingAnalytics,
            @JsonProperty("alerts") @Singular List<String> alerts) {
        this.tasks = tasks;
        this.failureRate = failureRate;
        this.pendingAnalytics = pendingAnalytics;
        this.alerts = alerts == null ? List.of() : List.copyOf(alerts);
    }
}
