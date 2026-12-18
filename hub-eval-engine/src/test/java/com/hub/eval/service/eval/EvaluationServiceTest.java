package com.hub.eval.service.eval;

import com.hub.core.enums.SutCapability;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskStatus;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.eval.EvalRunVO;
import com.hub.core.vo.eval.EvalSuiteVO;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.eval.evaluator.benchmark.BenchmarkSamples;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.service.registry.RuntimePluginCatalog;
import com.hub.eval.service.sut.SutRegistryService;
import com.hub.eval.sut.SutFingerprint;
import com.hub.infra.security.AuthorizationProperties;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 验证父级评测状态批量聚合和失败后的幂等重新分发。 */
class EvaluationServiceTest {

    /** 固定父运行错误用于检查公开状态。 */
    private static final String INCOMPLETE = "EVALUATION_SUBMISSION_INCOMPLETE";

    /** 评测库交互。 */
    private final EvaluationStore store = mock(EvaluationStore.class);

    /** 控制面调用。 */
    private final ControlPlaneClient control = mock(ControlPlaneClient.class);

    /** 真实推理提交入口。 */
    private final SutRegistryService suts = mock(SutRegistryService.class);

    /** 被测评测服务。 */
    private final EvaluationService service = new EvaluationService(store, control, new AuthorizationProperties(),
            mock(RuntimePluginCatalog.class), mock(BenchmarkSamples.class), suts);

    /** 报告只读取索引命中的一页，并在单次调用中聚合页内子任务。 */
    @Test
    void filtersAggregatedStatusBeforePaging() {
        var body = input();
        var last = snapshot("last", body, Map.of("a", "a3", "b", "b3"), null);
        when(store.succeeded("p", "query", 2, 1)).thenReturn(new PageVO<>(List.of(last), 2L, 2, 1));
        when(control.inferenceStates(any(), eq("session"), eq("p"), any())).thenReturn(List.of(
                task("a3", TaskStatus.SUCCEEDED), task("b3", TaskStatus.SUCCEEDED)));

        var page = service.runs("p", 2, 1, "query", TaskStatus.SUCCEEDED, request(Permission.PROJECT_READ));

        assertThat(page.getTotal()).isEqualTo(2);
        assertThat(page.getItems()).extracting(EvalRunVO::getId).containsExactly("last");
        verify(control).inferenceStates(any(), eq("session"), eq("p"),
                argThat(scope -> scope.getTaskIds().containsAll(List.of("a3", "b3")) && scope.getTaskIds().size() == 2));
        verify(store, never()).runs(eq("p"), eq("query"), eq(32), eq(0L));
        verify(control, never()).taskState(any(), any(), any());
    }

    /** 非全量候选或登记版本不符时禁止预占父任务。 */
    @Test
    void rejectsUnboundReleaseBeforeDispatch() {
        var body = input();
        var http = request(Permission.EVAL_WRITE);
        body.setCommitSha("a".repeat(40));
        body.setSamplingRate(new BigDecimal("0.05"));
        assertThrows(HubException.class, () -> service.submit("p", "key", body, http));
        body.setSamplingRate(BigDecimal.ONE);
        doThrow(new HubException(ErrorCode.CONFLICT, "版本不符"))
                .when(suts).requireReleaseVersion("p", "b", body.getCommitSha(), http);
        assertThrows(HubException.class, () -> service.submit("p", "key", body, http));
        verify(store, never()).reserve(any(), any(), any(), any(), any());
    }

    /** 证据缺失在写入父任务前拦截，原始领域错误继续向上返回。 */
    @Test
    void rejectedVersionDoesNotReserveParent() {
        mockSuite();
        var rejection = new HubException(ErrorCode.PRIVACY_EVIDENCE_REQUIRED, "补录隐私证据");
        when(control.evaluationReference(any(), eq("session"), eq("p"), eq("dataset"), eq("version"),
                eq(Permission.EVAL_WRITE))).thenThrow(rejection);

        assertThat(assertThrows(HubException.class,
                () -> service.submit("p", "key", input(), request(Permission.EVAL_WRITE)))).isSameAs(rejection);
        verify(store, never()).reserve(any(), any(), any(), any(), any());
    }

    /** 第二个被测版本失败后保留第一个的关联，只允许原提交者补提缺失任务。 */
    @Test
    void recordsAndResumesPartialSubmission() {
        mockSuite();
        var body = input();
        var http = request(Permission.EVAL_WRITE);
        var failure = new HubException(ErrorCode.SERVICE_UNAVAILABLE, "暂时不可用");
        String firstKey = "run:" + SutFingerprint.hash("a");
        String secondKey = "run:" + SutFingerprint.hash("b");
        when(store.reserve(eq("p"), eq("author"), eq("key"), eq(body), anyString()))
                .thenReturn(snapshot("run", body, Map.of(), null));
        when(suts.submitBound(eq("p"), eq(firstKey), any(), eq("suite"), eq("run"), eq(100), eq(http)))
                .thenReturn(task("child-a", TaskStatus.QUEUED));
        when(suts.submitBound(eq("p"), eq(secondKey), any(), eq("suite"), eq("run"), eq(100), eq(http)))
                .thenThrow(failure).thenReturn(task("child-b", TaskStatus.QUEUED));
        when(store.run("p", "run"))
                .thenReturn(snapshot("run", body, Map.of(), null))
                .thenReturn(snapshot("run", body, Map.of("a", "child-a"), INCOMPLETE))
                .thenReturn(snapshot("run", body, Map.of("a", "child-a"), INCOMPLETE))
                .thenReturn(snapshot("run", body, Map.of("a", "child-a"), INCOMPLETE))
                .thenReturn(snapshot("run", body, Map.of("a", "child-a"), INCOMPLETE))
                .thenReturn(snapshot("run", body, Map.of("a", "child-a", "b", "child-b"), null));
        when(store.beginDispatch(eq("p"), eq("run"), any())).thenReturn(true);
        when(store.renewDispatch(eq("p"), eq("run"), any())).thenReturn(true);
        when(control.inferenceStates(any(), eq("session"), eq("p"), any()))
                .thenReturn(List.of(task("child-a", TaskStatus.QUEUED)))
                .thenReturn(List.of(task("child-a", TaskStatus.QUEUED), task("child-b", TaskStatus.QUEUED)));
        when(store.submittedBy("p", "run", "author")).thenReturn(false, true);

        assertThat(assertThrows(HubException.class, () -> service.submit("p", "key", body, http))).isSameAs(failure);
        verify(store).link("p", "run", "a", "child-a");
        verify(store).finishDispatch(eq("p"), eq("run"), any(), eq(true));
        var incomplete = service.run("p", "run", request(Permission.PROJECT_READ));
        assertThat(incomplete.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(incomplete.getError()).isEqualTo(INCOMPLETE);
        assertThat(assertThrows(HubException.class, () -> service.command("p", "run", "resume", http))
                .getErrorCode()).isEqualTo(ErrorCode.FORBIDDEN);

        var resumed = service.command("p", "run", "resume", http);

        assertThat(resumed.getStatus()).isEqualTo(TaskStatus.QUEUED);
        assertThat(resumed.getError()).isNull();
        verify(suts).submitBound(eq("p"), eq(firstKey), any(), eq("suite"), eq("run"), eq(100), eq(http));
        verify(store).link("p", "run", "b", "child-b");
        verify(store).finishDispatch(eq("p"), eq("run"), any(), eq(false));
    }

    /** 失败父任务取消已接收的真实子任务，取消后的补提命令不会重新分发。 */
    @Test
    void cancelsAcceptedChildrenOfPartialRun() {
        var body = input();
        var children = Map.of("a", "child-a");
        var pending = snapshot("run", body, children, INCOMPLETE);
        var cancelled = snapshot("run", body, children, EvaluationStore.CANCELLED_SUBMISSION);
        when(store.run("p", "run")).thenReturn(pending, pending, pending, cancelled, cancelled);
        when(store.beginDispatch(eq("p"), eq("run"), any())).thenReturn(true);
        when(store.renewDispatch(eq("p"), eq("run"), any())).thenReturn(true);
        when(control.evaluationChildren(any(), eq("p"), any())).thenReturn(List.of());
        when(control.taskState("session", "p", "child-a")).thenReturn(task("child-a", TaskStatus.RUNNING));
        when(control.inferenceStates(any(), eq("session"), eq("p"), any()))
                .thenReturn(List.of(task("child-a", TaskStatus.RUNNING)))
                .thenReturn(List.of(task("child-a", TaskStatus.CANCELLED)));
        var request = request(Permission.EVAL_WRITE);
        request.addHeader("X-XSRF-TOKEN", "csrf");
        var failed = service.run("p", "run", request(Permission.PROJECT_READ));
        assertThat(failed.isCancellable()).isTrue();
        assertThat(failed.getChildStatuses()).containsEntry("a", TaskStatus.RUNNING);

        assertThat(service.command("p", "run", "cancel", request).getStatus()).isEqualTo(TaskStatus.CANCELLED);
        assertThat(service.command("p", "run", "resume", request).isCancellable()).isFalse();
        verify(control).taskCommand("session", "csrf", "p", "child-a", "cancel");
        verify(store).finishCancelledDispatch(eq("p"), eq("run"), any());
    }

    /** 固定套件标识与数据版本。 */
    private void mockSuite() {
        var suite = mock(EvalSuiteVO.class);
        when(suite.getId()).thenReturn("suite");
        when(suite.getDatasetId()).thenReturn("dataset");
        when(suite.getDatasetVersionId()).thenReturn("version");
        when(store.suite("p", "suite")).thenReturn(suite);
    }

    /**
     * 创建通过项目鉴权的测试请求。
     *
     * @param permission 已授权权限。
     * @return 带会话与授权标记的请求。
     */
    private MockHttpServletRequest request(Permission permission) {
        var request = new MockHttpServletRequest();
        request.setAttribute("hub.authorizedProject", "p");
        request.setAttribute("hub.authorizedPermission", permission);
        request.setAttribute("hub.subject", "author");
        request.addHeader("Cookie", "session");
        return request;
    }

    /**
     * 创建双 SUT 评测输入。
     *
     * @return 评测输入。
     */
    private EvalRunRequest input() {
        var body = new EvalRunRequest();
        body.setName("双版本评测");
        body.setSuiteId("suite");
        body.setSutIds(List.of("a", "b"));
        return body;
    }

    /**
     * 构造父评测持久化快照。
     *
     * @param id 父任务标识。
     * @param body 固定输入。
     * @param children 已关联任务。
     * @param error 分发错误。
     * @return 父评测快照。
     */
    private EvalRunSnapshot snapshot(String id, EvalRunRequest body, Map<String, String> children, String error) {
        return new EvalRunSnapshot(id, body, "hash", children, OffsetDateTime.now(), error);
    }

    /**
     * 构造控制面的实际子任务状态观测。
     *
     * @param id 子任务标识。
     * @param status 当前状态。
     * @return 子任务状态。
     */
    private TaskRunVO task(String id, TaskStatus status) {
        return TaskRunVO.builder().id(id).status(status).build();
    }

    /** 能力不足时在预占前失败，重评接口拒绝越权项目及外部伪造来源。 */
    @Test
    void refusesIncompatibleModesBeforeReservation() {
        mockSuite();
        var suite = store.suite("p", "suite");
        when(suite.getConfig()).thenReturn(Map.of("requiredCapabilities", List.of("LOGPROB")));
        var http = request(Permission.EVAL_WRITE);
        var body = input();
        var rejected = new HubException(ErrorCode.SUT_CAPABILITY_MISMATCH, "能力不足");
        doThrow(rejected).when(suts).requireCapabilities("p", body.getSutIds(), Set.of(SutCapability.LOGPROB), http);
        assertThat(assertThrows(HubException.class, () -> service.submit("p", "key", body, http))).isSameAs(rejected);
        body.setSourceEvaluationId("external");
        assertThrows(HubException.class, () -> service.submit("p", "key", body, http));
        assertThrows(HubException.class, () -> service.reEvaluate("other", "source", "key", "suite", http));
        verify(store, never()).reserve(any(), any(), any(), any(), any());
        verify(store, never()).run("other", "source");
    }

    /** 重评要求相同数据版本、相同自定义模板及完整预测，通过后禁用性能模式并绑定来源任务。 */
    @Test
    void validatesAndDispatchesReEvaluationSafely() {
        var http = request(Permission.EVAL_WRITE);
        var originalReq = input();
        originalReq.setPerformanceMode(true);
        var sourceRun = snapshot("src", originalReq, Map.of("a", "ca", "b", "cb"), null);
        when(store.run("p", "src")).thenReturn(sourceRun);
        when(control.inferenceStates(any(), eq("session"), eq("p"), any())).thenReturn(List.of(
                TaskRunVO.builder().id("ca").status(TaskStatus.SUCCEEDED).progress(100)
                        .checkpoint(Map.of("total", 3, "completed", 3)).build(),
                TaskRunVO.builder().id("cb").status(TaskStatus.SUCCEEDED).progress(100)
                        .checkpoint(Map.of("total", 3, "completed", 3)).build()));

        var now = OffsetDateTime.now();
        var oldSuite = EvalSuiteVO.builder().id("suite").name("suite").datasetId("dataset").datasetVersionId("v1")
                .evaluatorIds(List.of("m1")).config(Map.of("benchmark", "native")).createdAt(now).build();
        var wrongDatasetSuite = EvalSuiteVO.builder().id("other-suite").name("other").datasetId("dataset")
                .datasetVersionId("v2").evaluatorIds(List.of("m1")).config(Map.of("benchmark", "native"))
                .createdAt(now).build();
        var newSuite = EvalSuiteVO.builder().id("next-suite").name("next").datasetId("dataset").datasetVersionId("v1")
                .evaluatorIds(List.of("m1")).config(Map.of("benchmark", "native")).createdAt(now).build();
        when(store.suite("p", "suite")).thenReturn(oldSuite);
        when(store.suite("p", "other-suite")).thenReturn(wrongDatasetSuite);
        when(store.suite("p", "next-suite")).thenReturn(newSuite);

        assertThrows(HubException.class, () -> service.reEvaluate("p", "src", "k1", "other-suite", http));

        when(store.predictions("p", "ca")).thenReturn(3L);
        when(store.predictions("p", "cb")).thenReturn(2L);
        assertThrows(HubException.class, () -> service.reEvaluate("p", "src", "k2", "next-suite", http));

        when(store.predictions("p", "cb")).thenReturn(3L);
        var reservedReq = input();
        reservedReq.setSuiteId("next-suite");
        reservedReq.setSourceEvaluationId("src");
        var reservedRun = snapshot("re-eval", reservedReq, Map.of("a", "ra", "b", "rb"), null);
        when(store.reserve(eq("p"), any(), eq("k3"), argThat(req ->
                "src".equals(req.getSourceEvaluationId()) && !req.isPerformanceMode()
                        && "next-suite".equals(req.getSuiteId())), anyString()))
                .thenReturn(reservedRun);
        when(store.run("p", "re-eval")).thenReturn(reservedRun);
        when(control.inferenceStates(any(), eq("session"), eq("p"),
                argThat(scope -> scope.getTaskIds().contains("ra")))).thenReturn(List.of(
                task("ra", TaskStatus.QUEUED), task("rb", TaskStatus.QUEUED)));

        var created = service.reEvaluate("p", "src", "k3", "next-suite", http);
        assertThat(created.getId()).isEqualTo("re-eval");
        assertThat(created.isPerformanceMode()).isFalse();
    }
}
