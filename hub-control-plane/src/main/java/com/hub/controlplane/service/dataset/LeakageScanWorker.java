package com.hub.controlplane.service.dataset;

import com.hub.controlplane.config.LeakageProperties;
import com.hub.controlplane.converter.dataset.LeakageConverter;
import com.hub.controlplane.converter.task.TaskConverter;
import com.hub.controlplane.mapper.dataset.LeakageMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.task.TaskService;
import com.hub.core.dto.task.TaskClaimRequest;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.spi.LeakageSimilarityProvider;
import com.hub.core.vo.dataset.LeakageMatchVO;
import com.hub.core.vo.task.TaskLeaseVO;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 有界真实扫描 Worker，跨进程租约和逐候选断点由控制面持久化队列负责。 */
@Service
@Profile("middleware")
@ConditionalOnProperty(
        prefix = "hub.tasks",
        name = "worker-enabled",
        havingValue = "true",
        matchIfMissing = true)
@RequiredArgsConstructor
public class LeakageScanWorker {

    /** 日志不包含样本或异常正文。 */
    private static final Logger LOG = LoggerFactory.getLogger(LeakageScanWorker.class);

    /** 持久化任务。 */
    private final TaskService tasks;

    /** 当前观测读取。 */
    private final TaskMapper taskRows;

    /** 固定训练集和报告。 */
    private final LeakageMapper scans;

    /** 私有版本分片读取。 */
    private final DatasetSampleReader reader;

    /** 内容指纹与近重复算法。 */
    private final LeakageSimilarity similarity;

    /** 原子报告写入。 */
    private final LeakageScanTransactions transactions;

    /** 服务端资源边界。 */
    private final LeakageProperties policy;

    /** 可选相似度插件，默认没有外部调用。 */
    private final List<LeakageSimilarityProvider> extensions;

    /** 受应用生命周期管理的虚拟线程执行器。 */
    private final ExecutorService datasetImportExecutor;

    /** 每实例最多一个扫描，跨实例由数据库协调。 */
    private final AtomicBoolean active = new AtomicBoolean();

    /** 真实实例标识。 */
    private final String workerId = "control-leakage-" + UUID.randomUUID();

    /** 关闭时中断当前执行。 */
    private volatile Future<?> running;

    /** 停止领取标记。 */
    private volatile boolean closing;

    /** 周期领取本实例支持的真实扫描任务。 */
    @Scheduled(fixedDelayString = "${hub.tasks.poll-delay-millis:1000}")
    public void tick() {
        if (closing || !active.compareAndSet(false, true)) {
            return;
        }
        running =
                datasetImportExecutor.submit(
                        () -> {
                            try {
                                var lease =
                                        tasks.claim(
                                                new TaskClaimRequest(
                                                        workerId, List.of(TaskType.LEAKAGE_SCAN)));

                                if (lease != null) {
                                    execute(lease);
                                }
                            } catch (RuntimeException exception) {
                                LOG.warn("防泄漏调度暂不可用，将在下次轮询重试");
                            } finally {
                                active.set(false);
                            }
                        });
    }

    /**
     * 真实执行扫描，供隔离集成测试驱动；不暴露 HTTP 执行入口。
     *
     * @param lease 当前扫描租约。
     */
    public void execute(TaskLeaseVO lease) {
        try {
            String project = lease.getProjectId();
            String version = (String) lease.getPayload().get("versionId");
            var report =
                    LeakageConverter.report(scans.report(project, version, lease.getTask().getId()))
                            .orElseThrow();

            if (lease.getTask().getType() != TaskType.LEAKAGE_SCAN
                    || !report.getStatus().equals("PENDING")) {
                throw new IllegalStateException();
            }

            var training =
                    LeakageConverter.training(
                            scans.trainingForTask(project, lease.getTask().getId()));
            long trainingCount = training.stream().mapToLong(input -> input.getSampleCount()).sum();

            if (trainingCount > 0
                    && report.getCandidateCount() > policy.getMaxComparisons() / trainingCount) {
                fail(lease, "LEAKAGE_COMPARISON_LIMIT");
                return;
            }

            long completed = report.getScannedCount();
            while (completed < report.getCandidateCount()) {
                heartbeat(lease);
                var candidates = reader.read(project, version, completed, 10);

                if (candidates.isEmpty()) {
                    throw new IllegalStateException();
                }
                for (var candidate : candidates) {
                    if (candidate.getSplit() == DataSplit.TRAIN) {
                        throw new IllegalStateException();
                    }

                    var hash = similarity.contentHash(candidate);
                    var grams =
                            similarity.grams(
                                    candidate,
                                    report.getNgramSize(),
                                    policy.getMaxTextCodePoints());
                    LeakageMatchVO best = null;
                    for (var input : training) {
                        for (long offset = 0; offset < input.getSampleCount(); offset += 20) {
                            heartbeat(lease);
                            var samples = reader.read(project, input.getVersionId(), offset, 20);

                            if (samples.isEmpty()) {
                                throw new IllegalStateException();
                            }
                            for (var sample : samples) {
                                if (sample.getSplit() != DataSplit.TRAIN) {
                                    continue;
                                }

                                String method = "NGRAM";
                                double score =
                                        similarity.jaccard(
                                                grams,
                                                similarity.grams(
                                                        sample,
                                                        report.getNgramSize(),
                                                        policy.getMaxTextCodePoints()));

                                if (hash.equals(similarity.contentHash(sample))) {
                                    score = 1.0;
                                    method = "EXACT";
                                } else if (candidate.getModality() == sample.getModality()) {
                                    for (var extension : extensions) {
                                        double value = extension.similarity(candidate, sample);

                                        if (!Double.isFinite(value)
                                                || value < 0
                                                || value > 1
                                                || !extension
                                                        .getId()
                                                        .matches("[A-Za-z0-9_.@-]{1,100}")) {
                                            throw new IllegalStateException();
                                        }
                                        if (value > score) {
                                            score = value;
                                            method = extension.getId();
                                        }
                                    }
                                }
                                if (candidate.getModality() == sample.getModality()
                                        && score >= report.getSimilarityThreshold()
                                        && (best == null
                                                || score > best.getSimilarity()
                                                || score == 1.0 && method.equals("EXACT"))) {
                                    best =
                                            new LeakageMatchVO(
                                                    candidate.getId(),
                                                    input.getVersionId(),
                                                    sample.getId(),
                                                    method,
                                                    score);
                                }
                            }
                        }
                    }
                    heartbeat(lease);
                    transactions.checkpoint(lease, ++completed, best);
                }
            }
            transactions.complete(lease);
        } catch (RuntimeException exception) {
            if (!closing && !Thread.currentThread().isInterrupted()) {
                fail(lease, "LEAKAGE_SCAN_FAILED");
            }
        }
    }

    /**
     * 刷新实际进度和租约，取消在下一个有界读取点生效。
     *
     * @param lease 当前领取。
     */
    private void heartbeat(TaskLeaseVO lease) {
        if (closing || Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException();
        }

        var view =
                TaskConverter.row(
                                taskRows.find(lease.getProjectId(), lease.getTask().getId(), false))
                        .orElseThrow()
                        .getView();
        var status = view.isCancelRequested() ? TaskStatus.CANCELLED : TaskStatus.RUNNING;
        tasks.update(
                lease.getProjectId(),
                view.getId(),
                new TaskUpdateRequest(
                        lease.getLeaseToken(),
                        status,
                        view.getProgress(),
                        view.getCheckpoint(),
                        0L,
                        0L,
                        BigDecimal.ZERO,
                        null));

        if (status == TaskStatus.CANCELLED) {
            throw new IllegalStateException();
        }
    }

    /**
     * 安全结束当前失败任务，旧租约或已取消任务不能写入。
     *
     * @param lease 当前领取。
     * @param error 固定错误码。
     */
    private void fail(TaskLeaseVO lease, String error) {
        try {
            var view =
                    TaskConverter.row(
                                    taskRows.find(
                                            lease.getProjectId(), lease.getTask().getId(), false))
                            .orElseThrow()
                            .getView();
            tasks.update(
                    lease.getProjectId(),
                    view.getId(),
                    new TaskUpdateRequest(
                            lease.getLeaseToken(),
                            TaskStatus.FAILED,
                            view.getProgress(),
                            view.getCheckpoint(),
                            0L,
                            0L,
                            BigDecimal.ZERO,
                            error));
        } catch (RuntimeException exception) {
            LOG.warn("扫描领取已失效或任务已结束，停止写入");
        }
    }

    /** 应用关闭后释放执行线程，未完成扫描由租约超时重领。 */
    @PreDestroy
    public void stop() {
        closing = true;

        if (running != null) {
            running.cancel(true);
        }
    }
}
