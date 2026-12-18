package com.hub.eval.report;

import com.hub.core.bo.eval.TrendScope;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.report.FeedbackLookupRequest;
import com.hub.core.dto.report.ReportTaskScopeRequest;
import com.hub.core.enums.TaskStatus;
import com.hub.core.vo.eval.EvalSuiteVO;
import com.hub.core.vo.report.FeedbackProgressVO;
import com.hub.core.vo.report.FeedbackRetestVO;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.eval.analytics.ReportQueries;
import com.hub.eval.mapper.report.ReportScopeStore;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import com.hub.infra.security.AuthorizationProperties;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

/** 验证报告、对比和难例操作的评测作用域。 */
class ReportServiceTest {

    /**
     * 同项目不同套件在查询子任务和分析仓库之前即被拒绝。
     */
    @Test
    void rejectsComparisonAcrossSuites() {
        var evaluations = mock(EvaluationStore.class);
        var control = mock(ControlPlaneClient.class);
        var queries = mock(ReportQueries.class);
        var beans = new StaticListableBeanFactory(Map.of("queries", queries));
        var reports = new ReportService(evaluations, mock(SutRegistryMapper.class), mock(ReportScopeStore.class),
                beans.getBeanProvider(ReportQueries.class), control, new AuthorizationProperties(), new ObjectMapper(),
                new ReportPricing.Properties());
        when(evaluations.run("project", "baseline")).thenReturn(run("baseline", "suite-a"));
        when(evaluations.run("project", "candidate")).thenReturn(run("candidate", "suite-b"));
        var request = new MockHttpServletRequest();
        request.setAttribute("hub.authorizedProject", "project");
        request.setAttribute("hub.authorizedPermission", Permission.PROJECT_READ);

        var error = assertThrows(HubException.class, () -> reports.compare(
                "project", "candidate", "baseline", null, null, null, 1, 10, request));
        assertEquals(ErrorCode.INVALID_ARGUMENT, error.getErrorCode());
        verifyNoInteractions(queries, control);
    }

    /** 丢失回执后仍能从源样本找回失败尝试，只有发布后的真实复评才能补充得分。 */
    @Test
    void restoresFeedbackFromControlPlane() {
        var evaluations = mock(EvaluationStore.class);
        var control = mock(ControlPlaneClient.class);
        var queries = mock(ReportQueries.class);
        var scopes = mock(ReportScopeStore.class);
        var json = new ObjectMapper();
        var beans = new StaticListableBeanFactory(Map.of("queries", queries));
        var reports = new ReportService(evaluations, mock(SutRegistryMapper.class), scopes,
                beans.getBeanProvider(ReportQueries.class), control, new AuthorizationProperties(), json,
                new ReportPricing.Properties());
        var task = run("source", "suite");
        when(evaluations.run("project", "source")).thenReturn(new EvalRunSnapshot(
                "source", task.getRequest(), "hash", Map.of("sut", "child"), OffsetDateTime.now()));
        when(evaluations.suite("project", "suite")).thenReturn(mock(EvalSuiteVO.class));
        when(queries.clusters(any())).thenReturn(List.of(json.createObjectNode().put("total", 1)));
        when(queries.badcases(any(), eq(false))).thenReturn(List.of(json.createObjectNode()
                .put("sample_id", "sample").put("target_id", "sut").put("low_score", 0.2)));
        var progress = new FeedbackProgressVO();
        progress.setSampleId("sample");
        progress.setVersionId("retry");
        progress.setVersionStatus("DRAFT");
        progress.setImportStatus(TaskStatus.FAILED);
        var lookup = new FeedbackLookupRequest("source", Map.of("sample", ""));
        when(control.feedbackProgress(null, null, "project", lookup)).thenReturn(List.of(progress));
        var request = authorized();
        var failed = reports.badcases("project", "source", "", 1, 10, request).getItems().getFirst();
        assertEquals(TaskStatus.FAILED, failed.getFeedback().getImportStatus());
        assertEquals(0.2, failed.getScore());
        progress.setImportStatus(TaskStatus.SUCCEEDED);
        var retest = new FeedbackRetestVO("new-run", "new-suite", "sut", 0.9);
        when(scopes.retests("project", List.of("retry"), List.of("sample")))
                .thenReturn(Map.of("retry", Map.of("sample", List.of(retest))));
        var draft = reports.badcases("project", "source", "", 1, 10, request).getItems().getFirst();
        assertEquals(List.of(), draft.getFeedback().getRetests());
        progress.setVersionStatus("PUBLISHED");
        var published = reports.badcases("project", "source", "", 1, 10, request).getItems().getFirst();
        assertEquals("retry", published.getFeedbackDatasetVersionId());
        assertEquals(List.of(retest), published.getFeedback().getRetests());
    }

    /** 排行只查询控制面确认成功、具有真实样本总数的子任务，非法比例不会下发查询。 */
    @Test
    void validatesRankingScopeAndExpectedCount() {
        var evaluations = mock(EvaluationStore.class);
        var control = mock(ControlPlaneClient.class);
        var queries = mock(ReportQueries.class);
        var scopes = mock(ReportScopeStore.class);
        var beans = new StaticListableBeanFactory(Map.of("queries", queries));
        var reports = new ReportService(evaluations, mock(SutRegistryMapper.class), scopes,
                beans.getBeanProvider(ReportQueries.class), control, new AuthorizationProperties(), new ObjectMapper(),
                new ReportPricing.Properties());
        var request = authorized();
        assertThrows(HubException.class, () -> reports.leaderboard("project", "suite", "score", 0, "", 1, 10, request));
        assertThrows(HubException.class, () -> reports.leaderboard("project", "suite", "score", 101, "", 1, 10, request));
        verifyNoInteractions(scopes, queries, control);
        when(evaluations.bindings("project", "suite"))
                .thenReturn(List.of(new EvalMetricBinding("quality", "quality", "1", Map.of())));
        when(scopes.children("project", "suite", 5, "model")).thenReturn(Map.of("preview", "sut"));
        when(control.inferenceStates(null, null, "project", new ReportTaskScopeRequest(List.of("preview"))))
                .thenReturn(List.of(TaskRunVO.builder().id("preview").status(TaskStatus.SUCCEEDED)
                        .checkpoint(Map.of("total", 7)).build()));
        reports.leaderboard("project", "suite", "score", 5, "model", 1, 10, request);
        verify(queries).leaderboard(org.mockito.ArgumentMatchers.argThat(params ->
                "7".equals(params.get("expected")) && "preview".equals(params.get("tasks"))));
    }

    /**
     * 创建已通过项目读取权限检查的请求。
     *
     * @return 授权请求。
     */
    private MockHttpServletRequest authorized() {
        var request = new MockHttpServletRequest();
        request.setAttribute("hub.authorizedProject", "project");
        request.setAttribute("hub.authorizedPermission", Permission.PROJECT_READ);
        return request;
    }

    /**
     * 创建属于指定套件的固定评测运行。
     *
     * @param id 评测标识。
     * @param suite 套件标识。
     * @return 固定评测运行。
     */
    private EvalRunSnapshot run(String id, String suite) {
        var request = new EvalRunRequest();
        request.setSuiteId(suite);
        return new EvalRunSnapshot(id, request, "hash", Map.of(), OffsetDateTime.now());
    }

    /** 按子任务关联工程观测，保持多期顺序和分片样本数。 */
    @Test
    void joinsTrendDataAndSlicesByTask() {
        var evaluations = mock(EvaluationStore.class);
        var queries = mock(ReportQueries.class);
        var scopes = mock(ReportScopeStore.class);
        var json = new ObjectMapper();
        var beans = new StaticListableBeanFactory(Map.of("queries", queries));
        var reports = new ReportService(evaluations, mock(SutRegistryMapper.class), scopes,
                beans.getBeanProvider(ReportQueries.class), mock(ControlPlaneClient.class),
                new AuthorizationProperties(), json, new ReportPricing.Properties());
        var now = OffsetDateTime.now();
        when(scopes.trends("project", "suite", "s", 7, true, 100)).thenReturn(List.of(
                new TrendScope("t1", "s", now.minusDays(1), "PASS", "a"),
                new TrendScope("t2", "s", now, "FAIL", "b")));
        var first = json.createObjectNode().put("eval_task_id", "a").put("target_id", "s")
                .put("metric", "f1").put("value", 0.8).put("predictions", 2).put("total_cost", 4)
                .put("size", 2).put("tag", "math").put("p95", 13);
        first.putArray("observations").add(0.7).add(0.9);
        var second = first.deepCopy().put("eval_task_id", "b").put("total_cost", 8);
        when(queries.metrics("project", List.of("a", "b"))).thenReturn(List.of(second, first));
        when(queries.engineering("project", List.of("a", "b"))).thenReturn(List.of(second, first));
        var trend = reports.trends("project", "suite", "s", 7, true, 100, authorized());
        assertEquals("t1", trend.getFirst().getTaskId());
        assertEquals(2.0, trend.getFirst().getCostPerPrediction());
        assertEquals("FAIL", trend.getLast().getGateStatus());
        assertEquals(4.0, trend.getLast().getCostPerPrediction());
        var source = new EvalRunSnapshot("task", new EvalRunRequest(), "hash", Map.of("s", "a"), now);
        when(evaluations.run("project", "task")).thenReturn(source);
        when(queries.slices(eq("project"), any())).thenReturn(List.of(first));
        var slice = reports.slices("project", "task", authorized()).getFirst();
        assertEquals("math", slice.getTag());
        assertEquals(2, slice.getSampleCount());
        assertEquals(0.8, slice.getMean());
    }

    /** 趋势范围存储对空目标参数做安全归一化，并限制最大返回点数。 */
    @Test
    @SuppressWarnings("unchecked")
    void normalizesNullSutAndBoundsTrendScopeQuery() {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(any(String.class), any(Map.class), any(RowMapper.class))).thenReturn(List.of());
        var store = new ReportScopeStore(jdbc);
        assertEquals(List.of(), store.trends("project", "suite", null, 30, false, 0));
        verify(jdbc).query(
                org.mockito.ArgumentMatchers.argThat(sql -> sql.contains("LIMIT 500")),
                org.mockito.ArgumentMatchers.argThat((Map<String, ?> params) -> "".equals(params.get("sut"))),
                any(RowMapper.class));
    }

    /** 空任务也验证阈值，越界值不能绕过参数校验。 */
    @Test
    void validatesEmptyTaskThresholds() {
        var store = mock(EvaluationStore.class);
        var reports = new ReportService(store, null, null, null, null, null, null, null);
        when(store.run("project", "empty")).thenReturn(run("empty", "suite"));
        for (double threshold : new double[] {0, -1, 1.01, Double.NaN}) {
            assertThrows(HubException.class, () -> reports.clusters("project", "empty", threshold, authorized()));
            assertThrows(HubException.class, () -> reports.badcases(
                    "project", "empty", "", 1, 10, threshold, authorized()));
        }
        assertEquals(List.of(), reports.clusters("project", "empty", 1, authorized()));
    }

    /** 同页多条排名只按项目批量读取一次目标元数据。 */
    @Test
    void loadsLeaderboardTargetsInOneBatch() {
        var store = mock(EvaluationStore.class);
        var scopes = mock(ReportScopeStore.class);
        var suts = mock(SutRegistryMapper.class);
        var control = mock(ControlPlaneClient.class);
        var queries = mock(ReportQueries.class);
        var json = new ObjectMapper();
        var beans = new StaticListableBeanFactory(Map.of("queries", queries));
        var reports = new ReportService(store, suts, scopes, beans.getBeanProvider(ReportQueries.class),
                control, new AuthorizationProperties(), json, new ReportPricing.Properties());
        when(store.suite("project", "suite")).thenReturn(mock(EvalSuiteVO.class));
        when(store.bindings("project", "suite")).thenReturn(List.of(new EvalMetricBinding("f1", "f1", "1", Map.of())));
        when(scopes.children("project", "suite", 100, "")).thenReturn(Map.of("a", "first", "b", "second"));
        when(control.inferenceStates(any(), any(), eq("project"), any())).thenReturn(List.of(
                TaskRunVO.builder().id("a").checkpoint(Map.of("total", 1)).status(TaskStatus.SUCCEEDED).build(),
                TaskRunVO.builder().id("b").checkpoint(Map.of("total", 1)).status(TaskStatus.SUCCEEDED).build()));
        var row = json.createObjectNode().put("target_id", "first").put("total", 2)
                .put("evaluated_at", "2026-12-17 00:00:00.000");
        when(queries.leaderboard(any())).thenReturn(List.of(row, row.deepCopy().put("target_id", "second")));
        assertEquals(2, reports.leaderboard("project", "suite", "score", 100, "", 1, 10, authorized()).getTotal());
        verify(suts).findAll("project", List.of("first", "second"));
        org.mockito.Mockito.verifyNoMoreInteractions(suts);
    }
}
