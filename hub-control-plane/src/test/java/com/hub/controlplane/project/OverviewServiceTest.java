package com.hub.controlplane.project;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.hub.controlplane.entity.project.ProjectAuditEntity;
import com.hub.clients.eval.EvaluationClient;
import com.hub.controlplane.entity.task.TaskTrendProjection;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.impl.project.OverviewServiceImpl;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskStatus;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.eval.EvalRunVO;
import com.hub.core.vo.gate.GateSummaryVO;
import feign.FeignException;
import java.time.LocalDate;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 验证项目概览的聚合透传、空数据口径、门禁通过率为空和权限前置校验。 */
@ExtendWith(MockitoExtension.class)
class OverviewServiceTest {

    /** 项目、数据集与版本计数替身。 */
    @Mock
    private DatasetMapper datasets;

    /** 任务计数、最近评测任务与趋势替身。 */
    @Mock
    private TaskMapper tasks;

    /** 项目审计查询替身。 */
    @Mock
    private ProjectMapper projects;

    /** 项目归属与 RBAC 替身。 */
    @Mock
    private ProjectAccessService access;

    /** 评测引擎父级运行查询。 */
    @Mock
    private EvaluationClient evaluations;

    /** 被测概览服务。 */
    @InjectMocks
    private OverviewServiceImpl service;

    /**
     * 验证数据库聚合值、最近任务、审计活动与当日趋势按原样透传。
     *
     * <p>门禁通过率来自评测服务给出的直接计数。
     */
    @Test
    void passesAggregatesTasksActivitiesAndTrendThrough() {
        var today = LocalDate.now(ZoneOffset.UTC);
        var createdAt = OffsetDateTime.parse("2026-12-08T10:00:00Z");
        when(datasets.projectDatasetCount("project-1")).thenReturn(3L);
        when(datasets.publishedSampleTotal("project-1")).thenReturn(120L);
        when(datasets.projectVersionCount("project-1")).thenReturn(7L);
        when(tasks.runningCount("project-1")).thenReturn(2L);
        when(tasks.succeededCount("project-1")).thenReturn(9L);
        when(evaluations.gateSummary("project-1", "HUB_SESSION=example")).thenReturn(new GateSummaryVO(3, 4));
        when(evaluations.recentRuns("project-1", "HUB_SESSION=example", 10))
                .thenReturn(
                        new PageVO<>(List.of(
                                EvalRunVO.builder()
                                        .id("evaluation-parent")
                                        .name("回归评测")
                                        .sutIds(List.of("sut-a", "sut-b"))
                                        .status(TaskStatus.RUNNING)
                                        .progress(42)
                                        .createdAt(createdAt)
                                        .build()), 1, 1, 10));
        when(projects.audits("project-1", 10, 0L))
                .thenReturn(
                        List.of(
                                ProjectAuditEntity.builder()
                                        .id("event-1")
                                        .projectId("project-1")
                                        .subjectId("user-1")
                                        .action("PROJECT_UPDATED")
                                        .resourceId("project-1")
                                        .createdAt(createdAt)
                                        .build()));
        when(tasks.trend(eq("project-1"), any(OffsetDateTime.class), any(OffsetDateTime.class)))
                .thenReturn(
                        List.of(
                                TaskTrendProjection.builder()
                                        .day(today)
                                        .completed(4L)
                                        .failed(1L)
                                        .build()));

        var overview = service.overview("project-1", "HUB_SESSION=example");

        assertEquals(3L, overview.getDatasetCount());
        assertEquals(120L, overview.getSampleCount());
        assertEquals(7L, overview.getVersionCount());
        assertEquals(2L, overview.getRunningTaskCount());
        assertEquals(9L, overview.getCompletedTaskCount());
        assertEquals(new BigDecimal("0.750000"), overview.getGatePassRate());
        assertTrue(overview.isGateStatsAvailable());
        assertEquals(4L, overview.getGateDecisionCount());
        assertEquals(1, overview.getRecentTasks().size());
        assertTrue(overview.isRecentTasksAvailable());
        assertEquals("evaluation-parent", overview.getRecentTasks().get(0).getId());
        assertEquals("回归评测", overview.getRecentTasks().get(0).getName());
        assertEquals("EVALUATION", overview.getRecentTasks().get(0).getType());
        assertEquals("RUNNING", overview.getRecentTasks().get(0).getStatus());
        assertEquals(42, overview.getRecentTasks().get(0).getProgress());
        assertEquals(createdAt, overview.getRecentTasks().get(0).getCreatedAt());
        assertEquals(1, overview.getActivities().size());
        assertEquals("PROJECT_UPDATED", overview.getActivities().get(0).getTitle());
        assertEquals("AUDIT", overview.getActivities().get(0).getType());
        assertEquals(createdAt, overview.getActivities().get(0).getCreatedAt());
        assertEquals(14, overview.getTrend().size());
        assertEquals(today.toString(), overview.getTrend().get(13).getDate());
        assertEquals(4L, overview.getTrend().get(13).getCompleted());
        assertEquals(1L, overview.getTrend().get(13).getFailed());
        assertEquals(0L, overview.getTrend().get(12).getCompleted());
        assertEquals(today.minusDays(13L).toString(), overview.getTrend().get(0).getDate());
        verify(tasks)
                .trend(
                        eq("project-1"),
                        eq(today.minusDays(13L).atStartOfDay().atOffset(ZoneOffset.UTC)),
                        eq(today.plusDays(1L).atStartOfDay().atOffset(ZoneOffset.UTC)));
    }

    /** 验证没有数据时计数为 0、列表为空、趋势补齐 14 个零值点，门禁通过率保持为空。 */
    @Test
    void returnsZerosAndEmptyListsWhenProjectHasNoData() {
        when(projects.audits("project-1", 10, 0L)).thenReturn(List.of());
        when(tasks.trend(eq("project-1"), any(OffsetDateTime.class), any(OffsetDateTime.class)))
                .thenReturn(List.of());

        var overview = service.overview("project-1", null);
        var today = LocalDate.now(ZoneOffset.UTC);

        assertEquals(0L, overview.getDatasetCount());
        assertEquals(0L, overview.getSampleCount());
        assertEquals(0L, overview.getVersionCount());
        assertEquals(0L, overview.getRunningTaskCount());
        assertEquals(0L, overview.getCompletedTaskCount());
        assertNull(overview.getGatePassRate());
        assertTrue(overview.getRecentTasks().isEmpty());
        assertTrue(overview.getActivities().isEmpty());
        assertEquals(14, overview.getTrend().size());
        assertEquals(today.toString(), overview.getTrend().get(13).getDate());
        for (var point : overview.getTrend()) {
            assertEquals(0L, point.getCompleted());
            assertEquals(0L, point.getFailed());
        }
        // 构造入口必须复制集合，调用方修改原集合不得影响响应。
        assertThrows(UnsupportedOperationException.class, () -> overview.getTrend().clear());
        assertThrows(UnsupportedOperationException.class, () -> overview.getRecentTasks().clear());
        assertThrows(UnsupportedOperationException.class, () -> overview.getActivities().clear());
    }

    /** 验证服务入口先校验项目归属与 PROJECT_READ 权限，再执行聚合查询。 */
    @Test
    void requiresProjectReadPermissionBeforeAggregation() {
        when(projects.audits("project-1", 10, 0L)).thenReturn(List.of());
        when(tasks.trend(eq("project-1"), any(OffsetDateTime.class), any(OffsetDateTime.class)))
                .thenReturn(List.of());

        service.overview("project-1", null);

        verify(access).require("project-1", Permission.PROJECT_READ);
    }

    /** 评测引擎不可用时保持概览统计，近期运行列表安全降级为空。 */
    @Test
    void keepsCountsWhenEvaluationServiceIsUnavailable() {
        when(datasets.projectDatasetCount("project-1")).thenReturn(3L);
        when(evaluations.recentRuns("project-1", "HUB_SESSION=example", 10))
                .thenThrow(mock(FeignException.class));

        var overview = service.overview("project-1", "HUB_SESSION=example");

        assertEquals(3L, overview.getDatasetCount());
        assertTrue(overview.getRecentTasks().isEmpty());
        assertEquals(false, overview.isRecentTasksAvailable());
    }
}
