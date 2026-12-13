package com.hub.controlplane.service.impl.project;

import com.hub.clients.eval.EvaluationClient;
import com.hub.controlplane.config.OperationsProperties;
import com.hub.controlplane.converter.project.OverviewConverter;
import com.hub.controlplane.entity.task.TaskTrendProjection;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.project.OverviewService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.enums.Permission;
import com.hub.core.vo.gate.GateSummaryVO;
import com.hub.core.vo.project.OverviewTaskVO;
import com.hub.core.vo.project.OverviewTrendPointVO;
import com.hub.core.vo.project.OverviewVO;
import com.hub.core.vo.project.ProjectOperationsVO;
import feign.FeignException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/**
 * 项目概览只读查询实现。
 *
 * <p>任务统计使用控制面自有表，最近评测通过评测引擎的项目读取接口查询。
 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class OverviewServiceImpl implements OverviewService {

    /** 概览最多返回的最近评测任务与项目审计条数。 */
    private static final int RECENT_LIMIT = 10;

    /** 趋势固定回看的天数，包含今天。 */
    private static final int TREND_DAYS = 14;

    /** 数据集与版本只读查询。 */
    private final DatasetMapper datasets;

    /** 任务计数与按日趋势查询。 */
    private final TaskMapper tasks;

    /** 项目只追加审计查询。 */
    private final ProjectMapper projects;

    /** 项目归属与 RBAC 检查。 */
    private final ProjectAccessService access;

    /** 父级评测运行及其状态的权威数据源。 */
    private final EvaluationClient evaluations;

    /** 部署环境配置的告警阈值。 */
    private final OperationsProperties thresholds;

    /** {@inheritDoc} */
    @Override
    public OverviewVO overview(String projectId, String cookie) {
        access.require(projectId, Permission.PROJECT_READ);
        var recent = recentRuns(projectId, cookie);
        var gate = gateSummary(projectId, cookie);
        long decisions = gate.map(GateSummaryVO::getTotal).orElse(0L);

        return OverviewVO.builder()
                .datasetCount(datasets.projectDatasetCount(projectId))
                // 口径：项目内全部已发布版本的 sample_count 之和，同一数据集多个已发布版本会累计。
                .sampleCount(datasets.publishedSampleTotal(projectId))
                .versionCount(datasets.projectVersionCount(projectId))
                .runningTaskCount(tasks.runningCount(projectId))
                .completedTaskCount(tasks.succeededCount(projectId))
                .gatePassRate(decisions == 0 ? null : BigDecimal.valueOf(gate.orElseThrow().getPassed())
                        .divide(BigDecimal.valueOf(decisions), 6, RoundingMode.HALF_UP))
                .gateStatsAvailable(gate.isPresent())
                .gateDecisionCount(decisions)
                .recentTasks(recent.orElseGet(List::of))
                .recentTasksAvailable(recent.isPresent())
                .activities(OverviewConverter.activities(projects.audits(projectId, RECENT_LIMIT, 0L)))
                .trend(trend(projectId))
                .build();
    }

    /**
     * 读取权威统计，评测服务失败时保留概览的其他模块。
     *
     * @param project 项目。
     * @param cookie 原会话。
     * @return 可用的判定统计。
     */
    private Optional<GateSummaryVO> gateSummary(String project, String cookie) {
        if (cookie == null || cookie.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(evaluations.gateSummary(project, cookie));
        } catch (FeignException exception) {
            return Optional.empty();
        }
    }

    /**
     * 使用原会话读取可跳转的父级运行；评测侧不可用时保留其他概览数据。
     *
     * @param projectId 当前已授权项目。
     * @param cookie 用户原会话。
     * @return 当前项目最近的父级运行，评测接口不可用时为空 Optional。
     */
    private Optional<List<OverviewTaskVO>> recentRuns(String projectId, String cookie) {
        if (cookie == null || cookie.isBlank()) {
            return Optional.empty();
        }

        try {
            var page = evaluations.recentRuns(projectId, cookie, RECENT_LIMIT);
            return Optional.ofNullable(page).map(value -> value.getItems()).map(OverviewConverter::tasks);
        } catch (FeignException exception) {
            return Optional.empty();
        }
    }

    /**
     * 查询最近 14 个 UTC 自然日，并为没有任务的日期补 0。
     *
     * <p>SQL 只返回有任务的日期，这里逐日合并，保证趋势固定为连续 14 个点。日期边界按 UTC 计算，
     * 与数据库 {@code created_at AT TIME ZONE 'UTC'} 的口径一致。
     *
     * @param projectId 项目标识。
     * @return 按日期升序排列的 14 个趋势点。
     */
    private List<OverviewTrendPointVO> trend(String projectId) {
        var today = LocalDate.now(ZoneOffset.UTC);
        var from = today.minusDays(TREND_DAYS - 1L).atStartOfDay().atOffset(ZoneOffset.UTC);
        var to = today.plusDays(1L).atStartOfDay().atOffset(ZoneOffset.UTC);
        var observed = new HashMap<LocalDate, TaskTrendProjection>();

        for (var projection : tasks.trend(projectId, from, to)) {
            observed.put(projection.getDay(), projection);
        }

        var points = new ArrayList<OverviewTrendPointVO>(TREND_DAYS);

        for (int offset = TREND_DAYS - 1; offset >= 0; offset--) {
            var day = today.minusDays(offset);
            var projection = observed.get(day);

            if (projection == null) {
                points.add(OverviewConverter.trendPoint(day, 0L, 0L));
            } else {
                points.add(
                        OverviewConverter.trendPoint(
                                day, projection.getCompleted(), projection.getFailed()));
            }
        }

        return List.copyOf(points);
    }

    /** {@inheritDoc} */
    @Override
    public ProjectOperationsVO operations(String projectId, String cookie) {
        access.require(projectId, Permission.PROJECT_MANAGE);
        var metrics = tasks.operations(projectId);
        var pending = pendingAnalytics(projectId, cookie);
        var snapshot = ProjectOperationsVO.builder().tasks(metrics).pendingAnalytics(pending);
        if (metrics.getOldestWaitSeconds() >= thresholds.getQueueSeconds()) {
            snapshot.alert("QUEUE_DELAY");
        }
        if (metrics.getExpiredLeases() > 0) {
            snapshot.alert("EXPIRED_LEASE");
        }
        if (metrics.getP95DurationSeconds() != null
                && metrics.getP95DurationSeconds() >= thresholds.getDurationSeconds()) {
            snapshot.alert("SLOW_TASKS");
        }
        if (metrics.getFinished() > 0) {
            var failed = BigDecimal.valueOf(metrics.getFailed());
            var finished = BigDecimal.valueOf(metrics.getFinished());
            snapshot.failureRate(failed.divide(finished, 6, RoundingMode.HALF_UP));
            // 用原始次数比较，避免四舍五入后提前触发阈值。
            if (metrics.getFinished() >= thresholds.getMinimumFinished()
                    && failed.movePointRight(2).compareTo(
                            finished.multiply(BigDecimal.valueOf(thresholds.getFailurePercent()))) >= 0) {
                snapshot.alert("HIGH_FAILURE_RATE");
            }
        }
        if (metrics.getOverageTokens() > 0) {
            snapshot.alert("TOKEN_OVERAGE");
        }
        if (metrics.getFeedbackFailures() > 0) {
            snapshot.alert("FEEDBACK_FAILURE");
        }
        if (pending == null) {
            snapshot.alert("ANALYTICS_UNAVAILABLE");
        } else if (pending >= thresholds.getBacklog()) {
            snapshot.alert("ANALYTICS_BACKLOG");
        }
        return snapshot.build();
    }

    /**
     * 仅携带原会话读取评测端指标，缺少授权或远程异常时不伪造零积压。
     *
     * @param project 已授权项目。
     * @param cookie 用户会话。
     * @return 待确认修订数，无法读取时为空。
     */
    private Long pendingAnalytics(String project, String cookie) {
        if (cookie == null || cookie.isBlank()) {
            return null;
        }
        try {
            return evaluations.pendingAnalytics(project, cookie);
        } catch (FeignException unavailable) {
            return null;
        }
    }
}
