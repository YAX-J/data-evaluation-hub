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
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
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
        try {
            Consumer<InferenceSampleOutcome> completed = result -> {
                if (run.scoring != null) {
                    run.scoring.score(result, evaluated);
                }
                results.record(run.lease, config, hash, result);
                run.tokens.addAndGet(result.getBilledTokens());
            };
            String prior = run.scoring == null ? null : run.scoring.source((String) run.lease.getPayload().get("targetId"));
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
}
