package com.hub.eval.scheduler;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import com.hub.eval.evaluator.SuiteScoring;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.enums.Modality;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.SutInvocationException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.sut.SutAdapter;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.core.vo.sut.SutRegistrationVO;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.eval.mapper.sut.InferenceCheckpointMapper;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import com.hub.eval.sut.SutAdapters;
import com.hub.eval.sut.SutExecutionProperties;
import com.hub.eval.sut.SutFingerprint;
import com.hub.infra.security.AuthorizationProperties;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** 验证虚拟线程调度、失败隔离以及按样本断点恢复。 */
class InferenceWorkerTest {

    /** 单条样本失败不影响其余样本，第二代租约仅补跑失败样本。 */
    @Test
    void resumesOnlyIncompleteSamplesAfterMixedBatch() throws Exception {
        var control = mock(ControlPlaneClient.class);
        var registry = mock(SutRegistryMapper.class);
        var adapters = mock(SutAdapters.class);
        var adapter = mock(SutAdapter.class);
        var cache = mock(InferenceCache.class);
        var checkpoints = mock(InferenceCheckpointMapper.class);
        var results = mock(InferenceResultStore.class);
        var credential = mock(InferenceCredentialClient.class);
        var props = new SutExecutionProperties();
        var auth = new AuthorizationProperties();
        auth.setInternalToken("internal-token-for-test");

        var worker = new InferenceWorker(control, auth, props, registry, adapters, cache, checkpoints, results, credential,
                mock(com.hub.eval.evaluator.SuiteScoring.class));
        var target = SutRegistrationVO.builder().id("target").adapterId("test").version("v1")
                .status(ManagedStatus.ACTIVE).endpoint(URI.create("https://example.invalid")).config(Map.of()).build();
        when(registry.find("project", "target")).thenReturn(Optional.of(target));
        when(adapters.require("test")).thenReturn(adapter);
        when(adapter.canonicalConfigHash(any())).thenReturn("a".repeat(64));
        when(control.inferenceSamples(anyString(), eq("project"), eq("task"), anyString(), anyLong(), anyInt()))
                .thenReturn(List.of(sample("first", "A"), sample("broken", "B"), sample("third", "A")));

        Map<String, InferenceSampleOutcome> journal = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> invocations = new ConcurrentHashMap<>();
        List<TaskUpdateRequest> observations = new ArrayList<>();
        when(control.observeTask(anyString(), eq("project"), eq("task"), any())).thenAnswer(call -> {
            TaskUpdateRequest update = call.getArgument(3);
            observations.add(update);
            return TaskRunVO.builder().status(update.getStatus()).build();
        });
        when(checkpoints.summary("project", "task")).thenAnswer(call -> {
            long succeeded = journal.values().stream().filter(value -> value.getPrediction() != null).count();
            long tokens = journal.values().stream().mapToLong(InferenceSampleOutcome::getBilledTokens).sum();
            return Map.of("observed", journal.size(), "succeeded", succeeded, "tokens", tokens);
        });
        when(checkpoints.completed(eq("project"), eq("task"), any())).thenAnswer(call -> journal.entrySet().stream()
                .filter(entry -> entry.getValue().getPrediction() != null)
                .map(Map.Entry::getKey).collect(Collectors.toSet()));
        doAnswer(call -> {
            InferenceSampleOutcome outcome = call.getArgument(3);
            journal.put(outcome.getSample().getSampleId(), outcome);
            return null;
        }).when(results).record(any(), any(), anyString(), any());
        doAnswer(call -> {
            assertThat(Thread.currentThread().isVirtual()).isTrue();
            DataSample input = call.getArgument(3);
            int attempts = invocations.computeIfAbsent(input.getSampleId(), ignored -> new AtomicInteger()).incrementAndGet();
            if (input.getSampleId().equals("broken") && attempts == 1) {
                throw new SutInvocationException("SUT_INVALID_RESPONSE", false, "受控失败");
            }

            Consumer<InferenceSampleOutcome> accept = call.getArgument(5);
            var prediction = new PredictionResult(input.getSampleId(), "v1", Map.of("text", "ok"), 1L,
                    null, 1L, 1L, List.of());
            accept.accept(new InferenceSampleOutcome(input, SutFingerprint.sample(input), prediction, null, 2L));
            return null;
        }).when(cache).execute(any(), any(), anyString(), any(), any(), any());

        worker.execute(lease(1, 0));
        assertThat(observations.getLast().getStatus()).isEqualTo(TaskStatus.PAUSED);
        assertThat(observations.getLast().getCheckpoint()).containsEntry("failed", 1L).containsEntry("completed", 2L);
        assertThat(invocations.keySet()).containsExactlyInAnyOrder("first", "broken", "third");

        worker.execute(lease(2, 66));
        assertThat(observations.getLast().getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
        assertThat(observations.getLast().getProgress()).isEqualTo(100);
        assertThat(observations.getLast().getTokens()).isEqualTo(6);
        assertThat(invocations.get("broken").get()).isEqualTo(2);
        assertThat(invocations.get("first").get()).isOne();
        assertThat(invocations.get("third").get()).isOne();

        // 性能模式直接走真实调用路径，不能落入上方普通缓存分支。
        journal.clear();
        doAnswer(call -> {
            DataSample input = call.getArgument(2);
            Consumer<InferenceSampleOutcome> accept = call.getArgument(4);
            var prediction = new PredictionResult(input.getSampleId(), "v1", Map.of("text", "ok"), 1L,
                    null, 2L, 1L, List.of());
            accept.accept(new InferenceSampleOutcome(input, SutFingerprint.sample(input), prediction, null, 3L));
            return prediction;
        }).when(cache).predictFresh(any(), any(), any(), any(), any());
        var performance = lease(1, 0);
        var live = new LinkedHashMap<>(performance.getPayload());
        live.put("performanceMode", true);
        worker.execute(new TaskLeaseVO(performance.getTask(), "project", "current-lease", live, 1));
        assertThat(observations.getLast().getTokens()).isEqualTo(9);
        assertThat(observations.getLast().getCheckpoint()).containsEntry("performanceMode", true);

        // 固定单路分发，验证刚好耗尽时不再发起下一条，且超额不会在上报时截断。
        for (long budget : List.of(1L, 2L, 6L)) {
            journal.clear();
            var original = lease(1, 0);
            var payload = new LinkedHashMap<>(original.getPayload());
            payload.put("tokenBudget", budget);
            payload.put("concurrency", 1);
            worker.execute(new TaskLeaseVO(original.getTask(), "project", "current-lease", payload, 1));
            var last = observations.getLast();
            if (budget == 6) {
                assertThat(last.getStatus()).isEqualTo(TaskStatus.SUCCEEDED);
                assertThat(last.getTokens()).isEqualTo(6);
            } else {
                assertThat(last.getStatus()).isEqualTo(TaskStatus.FAILED);
                assertThat(last.getError()).isEqualTo("TOKEN_BUDGET_EXCEEDED");
                assertThat(journal).hasSize(1);
                assertThat(last.getTokens()).isEqualTo(2);
                assertThat(last.getCheckpoint()).containsEntry("overageTokens", 2L - budget);
            }
        }
    }

    /** 快速预检比例和分层名额精确，重放保持相同样本。 */
    @Test
    void choosesReproducibleProportionalPreview() {
        var samples = IntStream.range(0, 100)
                .mapToObj(index -> sample("s" + index, index < 75 ? "A" : "B")).toList();
        var first = new FastPreview(8);
        var second = new FastPreview(8);
        samples.forEach(first::count);
        samples.forEach(second::count);
        assertThat(first.allocate()).isEqualTo(8);
        assertThat(second.allocate()).isEqualTo(8);
        var selected = samples.stream().filter(first::select).toList();
        assertThat(selected).containsExactlyElementsOf(samples.stream().filter(second::select).toList());
        assertThat(selected.stream().filter(value -> value.getTags().contains("A"))).hasSize(6);
        assertThat(selected.stream().filter(value -> value.getTags().contains("B"))).hasSize(2);
    }

    /**
     * 构建来自同一固定版本的样本。
     *
     * @param id 样本标识。
     * @param tag 预检分层。
     * @return 受租约读取的样本。
     */
    private DatasetSampleVO sample(String id, String tag) {
        return new DatasetSampleVO(id, Modality.TEXT, DataSplit.EVAL, Map.of("prompt", id), List.of(tag));
    }

    /**
     * 模拟任务的新领取代次。
     *
     * @param attempt 领取代次。
     * @param progress 先前保存的进度。
     * @return 当前控制面租约。
     */
    private TaskLeaseVO lease(int attempt, int progress) {
        var task = TaskRunVO.builder().id("task").type(TaskType.EVALUATION).progress(progress)
                .status(TaskStatus.RUNNING).createdAt(OffsetDateTime.now()).build();
        return new TaskLeaseVO(task, "project", "current-lease", Map.of(
                "targetId", "target", "datasetVersionId", "version", "total", 3, "tokenBudget", 100,
                "concurrency", 2, "configHash", "a".repeat(64)), attempt);
    }

    /** 第一页仍有一个慢请求时第二页可调度，重评和取消均不会访问实时适配器。 */
    @Test
    void slidesAcrossSlowPageAndReplaysWithoutCallingTarget() throws Exception {
        var suites = mock(SuiteScoring.class);
        var control = mock(ControlPlaneClient.class);
        var registry = mock(SutRegistryMapper.class);
        var adapters = mock(SutAdapters.class);
        var adapter = mock(SutAdapter.class);
        var cache = mock(InferenceCache.class);
        var checkpoints = mock(InferenceCheckpointMapper.class);
        var results = mock(InferenceResultStore.class);
        var credential = mock(InferenceCredentialClient.class);
        var props = new SutExecutionProperties();
        var auth = new AuthorizationProperties();
        auth.setInternalToken("internal-token-for-test");

        var worker = new InferenceWorker(control, auth, props, registry, adapters, cache, checkpoints, results, credential,
                suites);
        var target = SutRegistrationVO.builder().id("target").adapterId("test").version("v1")
                .status(ManagedStatus.ACTIVE).endpoint(URI.create("https://example.invalid")).config(Map.of()).build();
        when(registry.find("project", "target")).thenReturn(Optional.of(target));
        when(adapters.require("test")).thenReturn(adapter);
        when(adapter.canonicalConfigHash(any())).thenReturn("a".repeat(64));
        when(control.inferenceSamples(anyString(), eq("project"), eq("task"), anyString(), anyLong(), anyInt()))
                .thenAnswer(call -> {
                    int offset = call.<Long>getArgument(4).intValue();
                    int size = call.getArgument(5);
                    return IntStream.range(offset, offset + size).mapToObj(i -> sample("s" + i, "A")).toList();
                });
        when(control.observeTask(anyString(), eq("project"), eq("task"), any()))
                .thenReturn(TaskRunVO.builder().status(TaskStatus.RUNNING).build());
        var total = new AtomicInteger();
        when(checkpoints.summary("project", "task")).thenAnswer(call ->
                Map.of("observed", total.get(), "succeeded", total.get(), "tokens", 0));
        var secondPage = new CountDownLatch(1);
        var active = new AtomicInteger();
        doAnswer(call -> {
            DataSample input = call.getArgument(3);
            assertThat(active.incrementAndGet()).isLessThanOrEqualTo(2);
            if ("s0".equals(input.getSampleId())) {
                assertThat(secondPage.await(5, TimeUnit.SECONDS)).isTrue();
            } else if ("s128".equals(input.getSampleId())) {
                secondPage.countDown();
            }
            active.decrementAndGet();
            total.incrementAndGet();
            return null;
        }).when(cache).execute(any(), any(), anyString(), any(), any(), any());
        var original = lease(1, 0);
        var payload = new LinkedHashMap<>(original.getPayload());
        payload.put("total", 129);
        worker.execute(new TaskLeaseVO(original.getTask(), "project", "lease", payload, 1));
        assertThat(total.get()).isEqualTo(129);

        total.set(0);
        var scoring = mock(SuiteScoring.RunScoring.class);
        when(suites.prepare("project", "suite", "parent")).thenReturn(scoring);
        when(scoring.mode()).thenReturn("[GENERATE]");
        when(scoring.source("target")).thenReturn("source");
        when(scoring.adapt(any())).thenAnswer(call -> call.getArgument(0));
        when(scoring.input(any())).thenAnswer(call -> call.getArgument(0));
        when(results.replay(eq("project"), eq("source"), any(), eq("v1"))).thenAnswer(call -> {
            DataSample input = call.getArgument(2);
            total.incrementAndGet();
            return new InferenceSampleOutcome(input, SutFingerprint.sample(input),
                    new PredictionResult(input.getSampleId(), "v1", Map.of("text", "a"), null, null, 0L, 0L, List.of()),
                    null, 0L, true);
        });
        payload.put("total", 3);
        payload.put("suiteId", "suite");
        payload.put("evalRunId", "parent");
        org.mockito.Mockito.clearInvocations(cache);
        worker.execute(new TaskLeaseVO(original.getTask(), "project", "lease", payload, 1));
        assertThat(total.get()).isEqualTo(3);
        org.mockito.Mockito.verify(scoring, org.mockito.Mockito.times(3)).score(any(), any());
        when(control.observeTask(anyString(), eq("project"), eq("task"), any()))
                .thenReturn(TaskRunVO.builder().status(TaskStatus.RUNNING).cancelRequested(true).build());
        worker.execute(original);
        org.mockito.Mockito.verifyNoInteractions(cache, credential);
    }

    /** 请求能力不同的任务不得复用预测。 */
    @Test
    void isolatesCapabilityModes() {
        String hash = "a".repeat(64);
        assertThat(InferenceWorker.modeHash(hash, "[]")).isEqualTo(hash);
        assertThat(InferenceWorker.modeHash(hash, "[GENERATE]"))
                .isNotEqualTo(InferenceWorker.modeHash(hash, "[STREAM]"));
    }

    /** repeatN > 1 时按独立槽位指纹采样，汇总均值、标准差、pass@N、pass^N 与总计费 Token。 */
    @Test
    void aggregatesRepeatSamplingStabilityAndIsolatesCacheSlots() throws Exception {
        var suites = mock(SuiteScoring.class);
        var scoring = mock(SuiteScoring.RunScoring.class);
        var control = mock(ControlPlaneClient.class);
        var registry = mock(SutRegistryMapper.class);
        var adapters = mock(SutAdapters.class);
        var adapter = mock(SutAdapter.class);
        var cache = mock(InferenceCache.class);
        var checkpoints = mock(InferenceCheckpointMapper.class);
        var results = mock(InferenceResultStore.class);
        var credential = mock(InferenceCredentialClient.class);
        var auth = new AuthorizationProperties();
        auth.setInternalToken("internal-token-for-test-repeat-sampling");

        var worker = new InferenceWorker(
                control, auth, new SutExecutionProperties(), registry, adapters, cache, checkpoints, results,
                credential, suites);
        var target = SutRegistrationVO.builder().id("target").adapterId("test").version("v1")
                .status(ManagedStatus.ACTIVE).endpoint(URI.create("https://example.invalid")).config(Map.of()).build();
        when(registry.find("project", "target")).thenReturn(Optional.of(target));
        when(adapters.require("test")).thenReturn(adapter);
        when(adapter.canonicalConfigHash(any())).thenReturn("a".repeat(64));
        when(suites.prepare("project", "suite", "parent")).thenReturn(scoring);
        when(scoring.mode()).thenReturn("[]");
        when(scoring.adapt(any())).thenAnswer(call -> call.getArgument(0));
        when(scoring.input(any())).thenAnswer(call -> call.getArgument(0));
        when(control.inferenceSamples(anyString(), eq("project"), eq("task"), anyString(), anyLong(), anyInt()))
                .thenReturn(List.of(sample("s1", "A")));

        var slotHashes = new ArrayList<String>();
        var recorded = new ArrayList<InferenceSampleOutcome>();
        when(control.observeTask(anyString(), eq("project"), eq("task"), any()))
                .thenReturn(TaskRunVO.builder().status(TaskStatus.RUNNING).build());
        when(checkpoints.summary("project", "task")).thenAnswer(call -> {
            long succeeded = recorded.stream().filter(item -> item.getPrediction() != null).count();
            long tokens = recorded.stream().mapToLong(InferenceSampleOutcome::getBilledTokens).sum();
            return Map.of("observed", recorded.size(), "succeeded", succeeded, "tokens", tokens);
        });

        var callCounter = new AtomicInteger();
        doAnswer(call -> {
            InferenceSampleOutcome trial = call.getArgument(0);
            int idx = callCounter.getAndIncrement();
            double scoreVal = idx < 2 ? 1.0 : 0.4;
            boolean passVal = idx < 2;
            trial.getMetrics().put("acc", com.hub.core.vo.eval.MetricScore.builder()
                    .metric("acc")
                    .score(scoreVal)
                    .rawScore(scoreVal)
                    .passed(passVal)
                    .reason("ok")
                    .build());
            return null;
        }).when(scoring).score(any(), any());

        doAnswer(call -> {
            String slotHash = call.getArgument(2);
            DataSample input = call.getArgument(3);
            Consumer<InferenceSampleOutcome> accept = call.getArgument(5);
            slotHashes.add(slotHash);
            var pred = PredictionResult.builder()
                    .sampleId(input.getSampleId())
                    .sutVersion("v1")
                    .output(Map.of("text", "ans-" + slotHashes.size()))
                    .trace(List.of())
                    .latencyMs(10L * slotHashes.size())
                    .inputTokens(4L)
                    .outputTokens(6L)
                    .usageComplete(true)
                    .build();
            accept.accept(new InferenceSampleOutcome(input, SutFingerprint.sample(input), pred, null, 10L, false));
            return null;
        }).when(cache).execute(any(), any(), anyString(), any(), any(), any());

        doAnswer(call -> {
            recorded.add(call.getArgument(3));
            return null;
        }).when(results).record(any(), any(), anyString(), any());

        var base = lease(1, 0);
        var payload = new LinkedHashMap<>(base.getPayload());
        payload.put("total", 1);
        payload.put("repeatN", 3);
        payload.put("suiteId", "suite");
        payload.put("evalRunId", "parent");
        worker.execute(new TaskLeaseVO(base.getTask(), "project", "lease", payload, 1));

        assertThat(slotHashes).hasSize(3);
        assertThat(java.util.Set.copyOf(slotHashes)).hasSize(3);
        assertThat(recorded).hasSize(1);
        var agg = recorded.getFirst();
        assertThat(agg.getBilledTokens()).isEqualTo(30L);
        assertThat(agg.getPrediction().getInputTokens()).isEqualTo(12L);
        assertThat(agg.getPrediction().getOutputTokens()).isEqualTo(18L);
        assertThat(agg.getPrediction().getLatencyMs()).isEqualTo(20L);
        var metric = agg.getMetrics().get("acc");
        assertThat(metric.getScore()).isCloseTo(0.8, org.assertj.core.api.Assertions.within(1e-9));
        assertThat(metric.isPassed()).isFalse();
        assertThat(metric.getReason()).contains("repeatN=3").contains("pass@3=2/3").contains("pass^3=0");
    }
}
