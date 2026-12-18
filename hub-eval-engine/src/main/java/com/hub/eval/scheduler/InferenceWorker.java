package com.hub.eval.scheduler;

import java.util.ArrayDeque;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.dto.task.TaskClaimRequest;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.exception.SutInvocationException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.sut.SutAdapter;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.eval.MetricScore;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.eval.evaluator.SuiteScoring;
import com.hub.eval.mapper.sut.InferenceCheckpointMapper;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import com.hub.eval.service.sut.SutRegistryService;
import com.hub.eval.sut.SutAdapters;
import com.hub.eval.sut.SutExecutionProperties;
import com.hub.eval.sut.SutFingerprint;
import com.hub.infra.security.AuthorizationProperties;
import feign.FeignException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 在控制面租约内调度推理，样本任务由 Java 21 虚拟线程执行。 */
@Component
@Profile("middleware")
@ConditionalOnProperty(prefix = "hub.analytics", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class InferenceWorker {

    /** 只记录固定任务事件，禁止写入外部异常详情。 */
    private static final Logger LOG = LoggerFactory.getLogger(InferenceWorker.class);

    /** 一次从不可变版本读取的样本上界。 */
    private static final int PAGE_SIZE = 128;

    /** 当前实例的任务领取身份。 */
    private final String workerId = "inference-" + UUID.randomUUID();

    /** 控制面任务与固定数据访问。 */
    private final ControlPlaneClient control;

    /** 受控内部服务凭证。 */
    private final AuthorizationProperties authorization;

    /** 运行参数。 */
    private final SutExecutionProperties properties;

    /** SUT 固定登记仓库。 */
    private final SutRegistryMapper registry;

    /** 已部署适配器目录。 */
    private final SutAdapters adapters;

    /** 按固定内容缓存的推理执行器。 */
    private final InferenceCache cache;

    /** 持久化断点和代次。 */
    private final InferenceCheckpointMapper checkpoints;

    /** 样本结果记录及分析投递。 */
    private final InferenceResultStore results;

    /** 只在未命中的实际请求里使用的专用取密。 */
    private final InferenceCredentialClient credentials;

    /** 套件任务才启用的冻结评判计划。 */
    private final SuiteScoring suites;

    /**
     * 仅领取本版本支持的推理任务，瞬态失败交给租约恢复。
     */
    @Scheduled(fixedDelayString = "${hub.inference.poll-delay:2000}")
    public void poll() {
        String token = authorization.getInternalToken();
        if (!properties.isWorkerEnabled() || token == null || token.length() < 32) {
            return;
        }
        try {
            var lease = control.claimTask(
                    token, new TaskClaimRequest(workerId, List.of(TaskType.EVALUATION), "sut-inference-v1"));
            if (lease != null && checkpoints.begin(lease.getProjectId(), lease.getTask().getId(), lease.getAttempt())) {
                execute(lease);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | ExecutionException exception) {
            LOG.warn("推理 Worker 本次执行中止，未确认任务将由控制面租约恢复");
        }
    }

    /**
     * 使用当前领取代次完成待推理样本，并将失败样本留作续评。
     *
     * @param lease 当前领取结果。
     * @throws InterruptedException 任务线程被中断。
     * @throws ExecutionException 样本断点无法可靠保存。
     */
    void execute(TaskLeaseVO lease) throws InterruptedException, ExecutionException {
        var run = new Run(lease);
        if (!run.report(TaskStatus.RUNNING, null)) {
            run.finish(TaskStatus.CANCELLED, null);
            return;
        }
        var payload = lease.getPayload();
        var target = registry.find(lease.getProjectId(), (String) payload.get("targetId")).orElse(null);
        if (target == null || target.getStatus() != ManagedStatus.ACTIVE) {
            run.finish(TaskStatus.FAILED, "SUT_TARGET_UNAVAILABLE");
            return;
        }
        var config = SutRegistryService.config(lease.getProjectId(), target);
        SutAdapter adapter;
        String configHash;
        try {
            adapters.validate(target.getAdapterId(), config);
            adapter = adapters.require(target.getAdapterId());
            String baseHash = adapter.canonicalConfigHash(config);
            if (!baseHash.equals(payload.get("configHash"))
                    || (payload.get("commitSha") != null && !target.getVersion().equals(payload.get("commitSha")))) {
                run.finish(TaskStatus.FAILED, "SUT_CONFIG_CHANGED");
                return;
            }
            configHash = SutFingerprint.hash(List.of(baseHash, payload.getOrDefault("credentialRevision", 0)));
        } catch (HubException exception) {
            run.finish(TaskStatus.FAILED, "SUT_CONFIGURATION_INVALID");
            return;
        }

        results.flush(lease);
        try {
            if (payload.get("suiteId") instanceof String suiteId) {
                run.scoring = suites.prepare(lease.getProjectId(), suiteId, (String) payload.get("evalRunId"));
                configHash = modeHash(configHash, run.scoring.mode());
            }
            if (payload.get("previewPercent") instanceof Number percent) {
                run.preview = new FastPreview(percent.intValue());
                for (long offset = 0; offset < run.sourceTotal && !run.cancelled; offset += PAGE_SIZE) {
                    run.read(offset).forEach(run.preview::count);
                    run.report(TaskStatus.RUNNING, null);
                }
                run.total = run.preview.allocate();
            }
            runSamples(run, adapter, config, configHash);
        } catch (FeignException.Conflict exception) {
            // 请求取消可与受租约样本读取同时发生，由最新心跳确定最终动作。
            if (run.report(TaskStatus.RUNNING, null)) {
                throw exception;
            }
        }

        if (run.cancelled) {
            run.finish(TaskStatus.CANCELLED, null);
        } else if (run.tokens.get() > run.budget) {
            run.finish(TaskStatus.FAILED, "TOKEN_BUDGET_EXCEEDED");
        } else {
            long succeeded = run.value(run.summary(), "succeeded");
            if (succeeded == run.total) {
                run.finish(TaskStatus.SUCCEEDED, null);
            } else if (run.tokens.get() >= run.budget) {
                run.finish(TaskStatus.FAILED, "TOKEN_BUDGET_EXCEEDED");
            } else {
                run.finish(TaskStatus.PAUSED, null);
            }
        }
    }

    /**
     * 有界分页读取，在线程池中按用户并发上限执行，协调线程定期续租。
     *
     * @param run 当前运行状态。
     * @param adapter 选定适配器。
     * @param config 固定调用配置。
     * @param hash 与凭证修订绑定的配置指纹。
     * @throws InterruptedException 任务线程被中断。
     * @throws ExecutionException 无法持久化样本。
     */
    private void runSamples(Run run, SutAdapter adapter, SutConfig config, String hash)
            throws InterruptedException, ExecutionException {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var completion = new ExecutorCompletionService<Void>(pool);
            var pending = new ArrayDeque<DatasetSampleVO>(PAGE_SIZE);
            long offset = 0;
            int active = 0;
            int completed = 0;
            try {
                // 仅保留一页待发样本。空出槽位就跨页补位，不等待前页的慢请求。
                while (!run.cancelled) {
                    while (active < run.concurrency && run.tokens.get() < run.budget && !run.cancelled) {
                        if (pending.isEmpty()) {
                            if (offset >= run.sourceTotal) {
                                break;
                            }
                            var page = run.read(offset);
                            offset += page.size();
                            if (run.preview != null) {
                                page = page.stream().filter(run.preview::select).toList();
                            }
                            var done = checkpoints.completed(run.lease.getProjectId(), run.lease.getTask().getId(),
                                    page.stream().map(DatasetSampleVO::getId).toList());
                            page.stream().filter(sample -> !done.contains(sample.getId())).forEach(pending::add);
                            run.heartbeat();
                            continue;
                        }
                        var sample = pending.removeFirst();
                        completion.submit(() -> {
                            predict(run, adapter, config, hash, sample);
                            return null;
                        });
                        active++;
                    }
                    if (active == 0 || run.cancelled) {
                        break;
                    }
                    var finished = completion.poll(4, TimeUnit.SECONDS);
                    if (finished != null) {
                        finished.get();
                        active--;
                        completed++;
                    }
                    if (completed >= PAGE_SIZE || (completed > 0 && finished == null)) {
                        results.flush(run.lease);
                        completed = 0;
                        run.report(TaskStatus.RUNNING, null);
                    } else {
                        run.heartbeat();
                    }
                }
            } finally {
                if (active > 0) {
                    pool.shutdownNow();
                }
            }
        }
    }

    /**
     * 运行单个样本，预测问题被记录，存储问题交由任务租约恢复。
     *
     * @param run 当前运行。
     * @param adapter 选定适配器。
     * @param config 调用配置。
     * @param hash 实际配置指纹。
     * @param source 已发布的样本。
     * @throws InterruptedException 推理中断。
     */
    private void predict(Run run, SutAdapter adapter, SutConfig config, String hash, DatasetSampleVO source)
            throws InterruptedException {
        var sample = new DataSample(source.getId(), source.getModality(), source.getSplit(),
                List.of((String) run.lease.getPayload().get("datasetVersionId")),
                source.getTags() == null ? List.of() : source.getTags(), source.getPayload());
        DataSample evaluated;
        DataSample input;
        try {
            evaluated = run.scoring == null ? sample : run.scoring.adapt(sample);
            input = run.scoring == null ? evaluated : run.scoring.input(evaluated);
        } catch (IllegalArgumentException exception) {
            results.record(run.lease, config, hash, new InferenceSampleOutcome(
                    sample, SutFingerprint.sample(sample), null, "BENCHMARK_SAMPLE_INVALID", 0L));
            return;
        }
        String prior = run.scoring == null ? null : run.scoring.source((String) run.lease.getPayload().get("targetId"));
        if (run.repeatN > 1 && prior == null) {
            predictRepeatTrials(run, adapter, config, hash, evaluated, input);
            return;
        }
        try {
            Consumer<InferenceSampleOutcome> completed = result -> {
                if (run.scoring != null) {
                    run.scoring.score(result, evaluated);
                }
                results.record(run.lease, config, hash, result);
                run.tokens.addAndGet(result.getBilledTokens());
            };
            if (prior != null) {
                completed.accept(results.replay(run.lease.getProjectId(), prior, input, config.getSutVersion()));
            } else if (Boolean.TRUE.equals(run.lease.getPayload().get("performanceMode"))) {
                cache.predictFresh(adapter, config, input, () -> credentials.consume(run.lease), completed);
            } else {
                cache.execute(adapter, config, hash, input, () -> credentials.consume(run.lease), completed);
            }
        } catch (SutInvocationException exception) {
            results.record(run.lease, config, hash, new InferenceSampleOutcome(
                    evaluated, SutFingerprint.sample(input), null, exception.getReason(), 0L));
        }
    }

    /** 只由协调线程更新的租约、进度与选样状态。 */
    private final class Run {

        /** 当前领取快照。 */
        private final TaskLeaseVO lease;

        /** 已发布版本的原始样本总数。 */
        private final long sourceTotal;

        /** 用户请求的并发上界。 */
        private final int concurrency;

        /** 单题独立采样次数（1..10）。 */
        private final int repeatN;

        /** 配额预占上界。 */
        private final long budget;

        /** 本轮已持久化的累计用量，供提交更多并发请求前判断预算。 */
        private final AtomicLong tokens;

        /** 本轮已选择的预检样本总数或全量总数。 */
        private long total;

        /** 当前并发运行的取消标记。 */
        private boolean cancelled;

        /** 最近一次已确认的百分比。 */
        private int progress;

        /** 最近一次成功续租的单调时刻。 */
        private long lastHeartbeat;

        /** 快速预检分层选择器。 */
        private FastPreview preview;

        /** 套件绑定的有界评判计划。 */
        private SuiteScoring.RunScoring scoring;

        /**
         * 从受控任务输入取得本次运行参数。
         *
         * @param lease 当前领取快照。
         */
        private Run(TaskLeaseVO lease) {
            this.lease = lease;
            var payload = lease.getPayload();
            sourceTotal = ((Number) payload.get("total")).longValue();
            concurrency = ((Number) payload.get("concurrency")).intValue();
            int requestedRepeat = payload.get("repeatN") instanceof Number repeat ? repeat.intValue() : 1;
            repeatN = Math.max(1, Math.min(10, requestedRepeat));
            budget = ((Number) payload.get("tokenBudget")).longValue();
            tokens = new AtomicLong(value(summary(), "tokens"));
            total = payload.get("previewPercent") instanceof Number percent
                    ? (sourceTotal * percent.intValue() + 99) / 100 : sourceTotal;
            progress = lease.getTask().getProgress();
        }

        /**
         * 读取不可变样本页，并验证没有数据缺页。
         *
         * @param offset 起始位置。
         * @return 真实样本。
         */
        private List<DatasetSampleVO> read(long offset) {
            int expected = (int) Math.min(PAGE_SIZE, sourceTotal - offset);
            var values = control.inferenceSamples(authorization.getInternalToken(),
                    lease.getProjectId(), lease.getTask().getId(), lease.getLeaseToken(), offset, expected);
            if (values.size() != expected) {
                throw new IllegalStateException("推理样本目录不完整");
            }
            return values;
        }

        /**
         * 查看持久化断点进度。
         *
         * @return 最新样本与用量摘要。
         */
        private Map<String, Object> summary() {
            return checkpoints.summary(lease.getProjectId(), lease.getTask().getId());
        }

        /**
         * 从数据库统计结果读取实际数值。
         *
         * @param snapshot 断点摘要。
         * @param key 指标名。
         * @return 对应数值。
         */
        private long value(Map<String, Object> snapshot, String key) {
            return ((Number) snapshot.get(key)).longValue();
        }

        /** 在等待 samples 或分析写入之间续租。 */
        private void heartbeat() {
            if (System.nanoTime() - lastHeartbeat >= TimeUnit.SECONDS.toNanos(5)) {
                report(TaskStatus.RUNNING, null);
            }
        }

        /**
         * 分析行确认后上报结束状态。
         *
         * @param status 目标状态。
         * @param error 可选安全原因。
         */
        private void finish(TaskStatus status, String error) {
            results.flush(lease);
            if (status == TaskStatus.SUCCEEDED && !report(TaskStatus.RUNNING, null)) {
                report(TaskStatus.CANCELLED, null);
            } else {
                report(status, error);
            }
        }

        /**
         * 汇总样本级断点并续租或结算。
         *
         * @param status 上报状态。
         * @param error 安全错误标识。
         * @return 当前控制面是否允许继续执行。
         */
        private boolean report(TaskStatus status, String error) {
            var snapshot = summary();
            long succeeded = value(snapshot, "succeeded");
            long observed = value(snapshot, "observed");
            long tokens = value(snapshot, "tokens");
            int computed = total == 0 ? 0 : (int) Math.min(99, succeeded * 100 / total);
            progress = status == TaskStatus.SUCCEEDED ? 100 : Math.max(progress, computed);
            var checkpoint = new LinkedHashMap<String, Object>();
            checkpoint.put("total", total);
            checkpoint.put("completed", succeeded);
            checkpoint.put("failed", observed - succeeded);
            checkpoint.put("actualTokens", tokens);
            checkpoint.put("tokenBudget", budget);
            checkpoint.put("overageTokens", Math.max(0L, tokens - budget));
            checkpoint.put("performanceMode", Boolean.TRUE.equals(lease.getPayload().get("performanceMode")));
            if (lease.getPayload().get("commitSha") instanceof String sha) {
                checkpoint.put("commitSha", sha);
            }
            var request = new TaskUpdateRequest(lease.getLeaseToken(), status, progress, checkpoint, 0L,
                    tokens, BigDecimal.ZERO, error);
            var state = control.observeTask(authorization.getInternalToken(), lease.getProjectId(),
                    lease.getTask().getId(), request);
            lastHeartbeat = System.nanoTime();
            cancelled = state.isCancelRequested();
            return !cancelled;
        }
    }

    /**
     * 旧套件沿用原始缓存地址，显式能力模式按有序声明隔离。
     *
     * @param hash 配置及凭证版本指纹。
     * @param mode 冻结的能力列表。
     * @return 推理缓存配置指纹。
     */
    static String modeHash(String hash, String mode) {
        return "[]".equals(mode) ? hash : SutFingerprint.hash(List.of(hash, mode));
    }

    /**
     * 为单样本执行多次独立槽位采样，汇总稳定性指标（均值、标准差、pass@N、pass^N）及累计用量。
     *
     * @param run 当前运行状态。
     * @param adapter 选定适配器。
     * @param config 固定调用配置。
     * @param hash 基准配置指纹。
     * @param evaluated 已适配的评测样本。
     * @param input 投影后的推理输入样本。
     * @throws InterruptedException 推理线程被中断。
     */
    private void predictRepeatTrials(
            Run run,
            SutAdapter adapter,
            SutConfig config,
            String hash,
            DataSample evaluated,
            DataSample input) throws InterruptedException {
        boolean performanceMode = Boolean.TRUE.equals(run.lease.getPayload().get("performanceMode"));
        var trials = new ArrayList<InferenceSampleOutcome>(run.repeatN);
        long consumedTokens = 0L;
        try {
            for (int slot = 0; slot < run.repeatN; slot++) {
                String slotHash = trialHash(hash, slot);
                var holder = new InferenceSampleOutcome[1];
                Consumer<InferenceSampleOutcome> collector = trial -> {
                    if (run.scoring != null) {
                        run.scoring.score(trial, evaluated);
                    }
                    holder[0] = trial;
                };
                if (performanceMode) {
                    cache.predictFresh(adapter, config, input, () -> credentials.consume(run.lease), collector);
                } else {
                    cache.execute(adapter, config, slotHash, input, () -> credentials.consume(run.lease), collector);
                }
                InferenceSampleOutcome trialOutcome = holder[0];
                if (trialOutcome == null || trialOutcome.getPrediction() == null) {
                    throw new SutInvocationException("SUT_INVALID_RESPONSE", false, "推理采样结果为空");
                }
                consumedTokens = Math.addExact(consumedTokens, trialOutcome.getBilledTokens());
                trials.add(trialOutcome);
            }
            var aggregated = aggregateTrials(evaluated, SutFingerprint.sample(input), trials);
            results.record(run.lease, config, hash, aggregated);
            run.tokens.addAndGet(aggregated.getBilledTokens());
        } catch (SutInvocationException exception) {
            results.record(run.lease, config, hash, new InferenceSampleOutcome(
                    evaluated, SutFingerprint.sample(input), null, exception.getReason(), consumedTokens));
            run.tokens.addAndGet(consumedTokens);
        }
    }

    /**
     * 将同一样本的多次独立采样结果合并为单条稳定分析记录。
     *
     * @param evaluated 评测样本。
     * @param sampleHash 输入指纹。
     * @param trials 多次独立采样结果（长度至少为 2）。
     * @return 聚合后的样本执行结果。
     */
    static InferenceSampleOutcome aggregateTrials(
            DataSample evaluated,
            String sampleHash,
            List<InferenceSampleOutcome> trials) {
        int n = trials.size();
        long billedTokens = 0L;
        long judgeTokens = 0L;
        int unmeteredJudgments = 0;
        boolean allCacheHit = true;

        var latencies = new ArrayList<Long>(n);
        var ttfts = new ArrayList<Long>(n);
        var tpots = new ArrayList<Double>(n);

        long totalInput = 0L;
        long totalOutput = 0L;
        boolean allCachedOrKnownTokens = true;
        boolean anyExplicitIncomplete = false;
        boolean anyExplicitComplete = false;

        for (InferenceSampleOutcome trial : trials) {
            billedTokens = Math.addExact(billedTokens, trial.getBilledTokens());
            judgeTokens = Math.addExact(judgeTokens, trial.getJudgeTokens());
            unmeteredJudgments += trial.getUnmeteredJudgments();
            boolean trialHit = Boolean.TRUE.equals(trial.getCacheHit());
            if (!trialHit) {
                allCacheHit = false;
            }
            PredictionResult pred = trial.getPrediction();
            if (pred.getLatencyMs() != null) {
                latencies.add(pred.getLatencyMs());
            }
            if (pred.getTtftMs() != null) {
                ttfts.add(pred.getTtftMs());
            }
            if (pred.getTpotMs() != null) {
                tpots.add(pred.getTpotMs());
            }
            if (Boolean.FALSE.equals(pred.getUsageComplete())) {
                anyExplicitIncomplete = true;
            } else if (Boolean.TRUE.equals(pred.getUsageComplete())) {
                anyExplicitComplete = true;
            }
            if (!trialHit) {
                if (pred.getInputTokens() == null || pred.getOutputTokens() == null) {
                    allCachedOrKnownTokens = false;
                } else {
                    totalInput = Math.addExact(totalInput, pred.getInputTokens());
                    totalOutput = Math.addExact(totalOutput, pred.getOutputTokens());
                }
            }
        }

        if (allCacheHit) {
            long cachedIn = 0L;
            long cachedOut = 0L;
            boolean cachedKnown = true;
            for (InferenceSampleOutcome trial : trials) {
                PredictionResult pred = trial.getPrediction();
                if (pred.getInputTokens() == null || pred.getOutputTokens() == null) {
                    cachedKnown = false;
                    break;
                }
                cachedIn = Math.addExact(cachedIn, pred.getInputTokens());
                cachedOut = Math.addExact(cachedOut, pred.getOutputTokens());
            }
            totalInput = cachedIn;
            totalOutput = cachedOut;
            allCachedOrKnownTokens = cachedKnown;
        }

        Long mergedInputTokens = allCachedOrKnownTokens ? totalInput : null;
        Long mergedOutputTokens = allCachedOrKnownTokens ? totalOutput : null;
        Boolean usageComplete = null;
        if (anyExplicitIncomplete) {
            usageComplete = false;
        } else if (anyExplicitComplete && mergedInputTokens != null && mergedOutputTokens != null) {
            usageComplete = true;
        }

        PredictionResult first = trials.get(0).getPrediction();
        var mergedPrediction = PredictionResult.builder()
                .sampleId(first.getSampleId())
                .sutVersion(first.getSutVersion())
                .output(first.getOutput())
                .trace(first.getTrace())
                .latencyMs(averageLong(latencies))
                .ttftMs(averageLong(ttfts))
                .tpotMs(averageDouble(tpots))
                .inputTokens(mergedInputTokens)
                .outputTokens(mergedOutputTokens)
                .usageComplete(usageComplete)
                .build();

        var aggregated = new InferenceSampleOutcome(
                evaluated, sampleHash, mergedPrediction, null, billedTokens, allCacheHit);
        aggregated.setJudgeTokens(judgeTokens);
        aggregated.setUnmeteredJudgments(unmeteredJudgments);

        Set<String> metricKeys = new LinkedHashSet<>();
        for (InferenceSampleOutcome trial : trials) {
            metricKeys.addAll(trial.getMetrics().keySet());
            metricKeys.addAll(trial.getMetricFailures().keySet());
        }

        for (String metric : metricKeys) {
            String failure = null;
            var scores = new ArrayList<MetricScore>(n);
            for (InferenceSampleOutcome trial : trials) {
                if (trial.getMetricFailures().containsKey(metric)) {
                    failure = trial.getMetricFailures().get(metric);
                    break;
                }
                MetricScore score = trial.getMetrics().get(metric);
                if (score == null) {
                    failure = "REPEAT_TRIAL_INCOMPLETE";
                    break;
                }
                scores.add(score);
            }
            if (failure != null) {
                aggregated.getMetricFailures().put(metric, failure);
                continue;
            }
            double sum = 0.0;
            double rawSum = 0.0;
            boolean allRawPresent = true;
            int passCount = 0;
            for (MetricScore item : scores) {
                sum += item.getScore();
                if (item.getRawScore() == null) {
                    allRawPresent = false;
                } else {
                    rawSum += item.getRawScore();
                }
                if (item.isPassed()) {
                    passCount++;
                }
            }
            double mean = Math.max(0.0, Math.min(1.0, sum / n));
            double varianceSum = 0.0;
            for (MetricScore item : scores) {
                double diff = item.getScore() - mean;
                varianceSum += diff * diff;
            }
            double std = n > 1 ? Math.sqrt(varianceSum / (n - 1)) : 0.0;
            boolean passAll = passCount == n;
            Double rawMean = allRawPresent ? rawSum / n : null;
            String summaryReason = truncateReason(String.format(
                    Locale.ROOT,
                    "repeatN=%d mean=%.4f std=%.4f pass@%d=%d/%d pass^%d=%d | %s",
                    n, mean, std, n, passCount, n, n, passAll ? 1 : 0, scores.get(0).getReason()));
            aggregated.getMetrics().put(metric, MetricScore.builder()
                    .metric(metric)
                    .score(mean)
                    .rawScore(rawMean)
                    .passed(passAll)
                    .reason(summaryReason)
                    .build());
        }
        return aggregated;
    }

    /**
     * 为多轮独立采样分配隔离的缓存配置槽位指纹。
     *
     * @param baseHash 基准配置指纹。
     * @param slot 采样槽位序号（从 0 开始）。
     * @return 槽位隔离指纹。
     */
    static String trialHash(String baseHash, int slot) {
        return SutFingerprint.hash(List.of(baseHash, "repeat-slot:" + slot));
    }

    /**
     * 计算非空长整型观测的算术均值。
     *
     * @param values 观测列表。
     * @return 四舍五入后的均值，无观测时为空。
     */
    private static Long averageLong(List<Long> values) {
        if (values.isEmpty()) {
            return null;
        }
        double sum = 0.0;
        for (Long value : values) {
            sum += value;
        }
        return Math.round(sum / values.size());
    }

    /**
     * 计算非空双精度观测的算术均值。
     *
     * @param values 观测列表。
     * @return 均值，无观测时为空。
     */
    private static Double averageDouble(List<Double> values) {
        if (values.isEmpty()) {
            return null;
        }
        double sum = 0.0;
        for (Double value : values) {
            sum += value;
        }
        return sum / values.size();
    }

    /**
     * 限制聚合评分原因长度，避免超长明细污染分析字段。
     *
     * @param reason 原始原因文本。
     * @return 截断后的文本。
     */
    private static String truncateReason(String reason) {
        if (reason.length() <= 512) {
            return reason;
        }
        return reason.substring(0, 509) + "...";
    }
}
