package com.hub.controlplane.service.dataset;

import com.hub.controlplane.converter.dataset.DatasetConverter;
import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.controlplane.converter.task.TaskConverter;
import com.hub.controlplane.infrastructure.DatasetObjectStore;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.task.TaskService;
import com.hub.core.bo.dataset.DatasetSampleIndex;
import com.hub.core.bo.dataset.DatasetShard;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.dto.task.TaskClaimRequest;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Modality;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import org.apache.avro.generic.GenericRecord;
import org.apache.parquet.hadoop.ParquetWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 真实导入 Worker，每实例至多一个执行；持久化分片边界支持服务重启续跑。 */
@Service
@Profile("middleware")
@ConditionalOnProperty(
        prefix = "hub.tasks",
        name = "worker-enabled",
        havingValue = "true",
        matchIfMissing = true)
@RequiredArgsConstructor
public class DatasetImportWorker {

    /** 安全运行日志，不记录样本或异常正文。 */
    private static final Logger LOG = LoggerFactory.getLogger(DatasetImportWorker.class);

    /** 任务领取和租约状态机。 */
    private final TaskService tasks;

    /** 内部任务观测读取。 */
    private final TaskMapper taskRows;

    /** 本服务拥有的版本目录。 */
    private final DatasetMapper datasets;

    /** 真实私有对象读写。 */
    private final DatasetObjectStore store;

    /** 流式解析与 Parquet 编码。 */
    private final DatasetFiles files;

    /** 受限字段映射与确定性编码。 */
    private final DatasetSampleConverter converter;

    /** 有边界的短事务。 */
    private final DatasetImportTransactions transactions;

    /** 容器托管的虚拟线程执行器。 */
    private final ExecutorService datasetImportExecutor;

    /** 实例内并发限制；跨实例通过数据库领取隔离。 */
    private final AtomicBoolean active = new AtomicBoolean();

    /** 本进程随机实例标识。 */
    private final String workerId = "control-import-" + UUID.randomUUID();

    /** 当前可中断任务。 */
    private volatile Future<?> running;

    /** 关闭后不再领取，原租约超时后可由新进程恢复。 */
    private volatile boolean closing;

    /** 周期领取真实队列，不在调度线程执行文件 IO。 */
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
                                                        workerId,
                                                        List.of(TaskType.DATASET_IMPORT)));

                                if (lease != null) {
                                    execute(lease);
                                }
                            } catch (RuntimeException exception) {
                                LOG.warn("导入调度暂不可用，将在下一次轮询重试");
                            } finally {
                                active.set(false);
                            }
                        });
    }

    /**
     * 执行一次真实领取，公开此 Java 方法供隔离集成测试驱动，不暴露 HTTP 入口。
     *
     * @param lease 当前控制面领取的任务。
     */
    public void execute(TaskLeaseVO lease) {
        Path source = null;

        try {
            var payload = lease.getPayload();
            var dataset = (String) payload.get("datasetId");
            var version = (String) payload.get("versionId");
            var prefix = store.prefix(lease.getProjectId(), dataset, version);
            var sourceKey = (String) payload.get("sourceKey");

            if (lease.getTask().getType() != TaskType.DATASET_IMPORT
                    || !sourceKey.startsWith(prefix + "source-")) {
                throw new HubException(ErrorCode.FORBIDDEN, "导入源归属不合法");
            }

            var current = heartbeat(lease, lease.getTask());
            source = Files.createTempFile("hub-import-", ".source");
            store.download(
                    sourceKey,
                    (String) payload.get("sourceVersionId"),
                    source,
                    DatasetImportService.MAX_UPLOAD);
            var digest = MessageDigest.getInstance("SHA-256");

            try (var input = Files.newInputStream(source)) {
                var buffer = new byte[65536];
                int length;
                while ((length = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, length);
                }
            }
            if (!HexFormat.of().formatHex(digest.digest()).equals(payload.get("inputHash"))) {
                throw new HubException(ErrorCode.INVALID_PAYLOAD, "IMPORT_SOURCE_HASH");
            }

            var format = (String) payload.get("format");
            long[] total = {0};
            TaskRunVO[] observed = {current};
            files.read(
                    source,
                    format,
                    (ordinal, value) -> {
                        total[0] = ordinal + 1;

                        if (ordinal % 1000 == 0) {
                            observed[0] = heartbeat(lease, observed[0]);
                        }
                    });

            if (total[0] == 0) {
                throw new HubException(ErrorCode.INVALID_PAYLOAD, "IMPORT_EMPTY:line=1");
            }

            var options = converter.options(payload.get("options"));
            var snapshot =
                    DatasetConverter.row(
                                    datasets.version(lease.getProjectId(), dataset, version, false))
                            .orElseThrow();

            try (var cursor =
                    new ImportCursor(
                            lease, options, total[0], observed[0], snapshot.getModality())) {
                files.read(source, format, cursor::accept);
                cursor.flush();
                var manifest = Files.createTempFile("hub-manifest-", ".json");
                String manifestKey = prefix + "manifest-" + UUID.randomUUID() + ".json";
                String objectVersion = null;
                boolean committed = false;

                try {
                    Files.writeString(
                            manifest,
                            converter.encode(
                                    Map.of(
                                            "projectId",
                                            lease.getProjectId(),
                                            "datasetId",
                                            dataset,
                                            "versionId",
                                            version,
                                            "inputHash",
                                            payload.get("inputHash"),
                                            "shards",
                                            DatasetConverter.shards(
                                                    datasets.shards(
                                                            lease.getProjectId(), version)))),
                            StandardCharsets.UTF_8);
                    objectVersion = store.put(manifestKey, manifest);
                    transactions.complete(lease, manifestKey, Files.size(manifest));
                    committed = true;
                } finally {
                    if (!committed && objectVersion != null) {
                        removeQuietly(manifestKey, objectVersion);
                    }
                    Files.deleteIfExists(manifest);
                }
            }
        } catch (Exception exception) {
            if (!Thread.currentThread().isInterrupted()) {
                var message =
                        exception instanceof HubException
                                ? exception.getMessage()
                                : "IMPORT_EXECUTION_FAILED";
                boolean cancelled = "IMPORT_CANCEL_REQUESTED".equals(message);
                var code =
                        message != null && message.matches("IMPORT_[A-Z_]+(:line=[0-9]+)?")
                                ? message
                                : "IMPORT_EXECUTION_FAILED";
                reportFailure(
                        lease,
                        cancelled ? TaskStatus.CANCELLED : TaskStatus.FAILED,
                        cancelled ? null : code);
            }
        } finally {
            if (source != null) {
                try {
                    Files.deleteIfExists(source);
                } catch (Exception exception) {
                    LOG.warn("导入本机临时文件等待清理");
                }
            }
        }
    }

    /** 周期清理终态任务的暂存源对象；失败后继续重试，不改变已经冻结的版本。 */
    @Scheduled(fixedDelay = 30000)
    public void cleanSources() {
        try {
            for (var task : TaskConverter.rows(taskRows.pendingSourceCleanup())) {
                var payload = task.getPayload();
                var prefix =
                        store.prefix(
                                task.getProjectId(),
                                (String) payload.get("datasetId"),
                                (String) payload.get("versionId"));
                var key = (String) payload.get("sourceKey");

                if (key != null && key.startsWith(prefix + "source-")) {
                    store.remove(key, (String) payload.get("sourceVersionId"));
                    taskRows.sourceCleaned(task.getProjectId(), task.getView().getId());
                }
            }
        } catch (RuntimeException exception) {
            LOG.warn("导入源对象清理暂不可用，将重试");
        }
    }

    /** 停止领取并中断当前执行，持久化断点保留供新进程领取恢复。 */
    @PreDestroy
    public void stop() {
        closing = true;
        var execution = running;

        if (execution != null) {
            execution.cancel(true);
        }
    }

    /**
     * 续租并查看是否请求取消。
     *
     * @param lease 当前领取。
     * @param observed 最新已提交观测。
     * @return 当前真实状态。
     */
    private TaskRunVO heartbeat(TaskLeaseVO lease, TaskRunVO observed) {
        var result =
                tasks.update(
                        lease.getProjectId(),
                        lease.getTask().getId(),
                        new TaskUpdateRequest(
                                lease.getLeaseToken(),
                                TaskStatus.RUNNING,
                                observed.getProgress(),
                                observed.getCheckpoint(),
                                observed.getStorageBytes(),
                                observed.getTokens(),
                                observed.getCost(),
                                null));

        if (result.isCancelRequested() || Thread.currentThread().isInterrupted()) {
            throw new HubException(ErrorCode.CONFLICT, "IMPORT_CANCEL_REQUESTED");
        }

        return result;
    }

    /**
     * 仅以当前租约结束失败或取消任务，失效 Worker 的结果不会覆盖新领取者。
     *
     * @param lease 当前领取。
     * @param status 失败或取消。
     * @param error 安全错误码。
     */
    private void reportFailure(
            TaskLeaseVO lease,
            TaskStatus status,
            String error) {
        try {
            var view =
                    TaskConverter.row(
                                    taskRows.find(
                                            lease.getProjectId(), lease.getTask().getId(), false))
                            .orElseThrow()
                            .getView();

            if (view.getStatus() == TaskStatus.RUNNING) {
                var terminal = view.isCancelRequested() ? TaskStatus.CANCELLED : status;
                tasks.update(
                        lease.getProjectId(),
                        view.getId(),
                        new TaskUpdateRequest(
                                lease.getLeaseToken(),
                                terminal,
                                view.getProgress(),
                                view.getCheckpoint(),
                                view.getStorageBytes(),
                                view.getTokens(),
                                view.getCost(),
                                terminal == TaskStatus.CANCELLED ? null : error));
            }
        } catch (RuntimeException exception) {
            LOG.warn("导入结束回报未提交，持久化断点等待租约恢复");
        }
    }

    /**
     * 尽力清理没有被事务引用的本次对象版本。
     *
     * @param key 本次随机对象键。
     * @param version 本次写入版本。
     */
    private void removeQuietly(String key, String version) {
        try {
            store.remove(key, version);
        } catch (RuntimeException exception) {
            LOG.warn("未引用的导入暂存对象等待清理");
        }
    }

    /** 单次执行的有界分片写入过程，拥有流资源与提交行为，不是跨层数据对象。 */
    private final class ImportCursor implements AutoCloseable {

        /** 当前租约。 */
        private final TaskLeaseVO lease;

        /** 本次导入的原始选项。 */
        private final DatasetImportRequest options;

        /** 总行数用于实际进度计算。 */
        private final long total;

        /** 固定资产模态。 */
        private final Modality modality;

        /** 已提交断点前的行均跳过。 */
        private final long resumedRows;

        /** 当前未提交目录，最多一千行。 */
        private final List<DatasetSampleIndex> batch = new ArrayList<>();

        /** 当前有界批次的重复标识检查。 */
        private final HashSet<String> ids = new HashSet<>();

        /** 最新真实任务观测。 */
        private TaskRunVO observed;

        /** 当前真实 Parquet 流。 */
        private ParquetWriter<GenericRecord> writer;

        /** 当前本机随机临时路径。 */
        private Path path;

        /** 已处理的完整行数。 */
        private long rows;

        /** 下一分片序号。 */
        private int shardIndex;

        /** 本批次的载荷体积近似上界，用于提前关闭分片。 */
        private long batchBytes;

        /** 累计规范化数据边界。 */
        private long normalizedBytes;

        /**
         * 恢复真实持久化断点。
         *
         * @param lease 当前领取。
         * @param options 导入选项。
         * @param total 总行数。
         * @param observed 当前观测。
         * @param modality 资产模态。
         */
        private ImportCursor(
                TaskLeaseVO lease,
                DatasetImportRequest options,
                long total,
                TaskRunVO observed,
                Modality modality) {
            this.lease = lease;
            this.options = options;
            this.total = total;
            this.observed = observed;
            this.modality = modality;
            resumedRows = ((Number) observed.getCheckpoint().getOrDefault("rows", 0)).longValue();
            rows = resumedRows;
            shardIndex = ((Number) observed.getCheckpoint().getOrDefault("shards", 0)).intValue();
            normalizedBytes =
                    ((Number) observed.getCheckpoint().getOrDefault("normalizedBytes", 0))
                            .longValue();
        }

        /**
         * 转换一条实际输入，恢复后不重复写入已提交样本。
         *
         * @param ordinal 稳定行序号。
         * @param raw 受限对象。
         */
        private void accept(long ordinal, Map<String, Object> raw) {
            if (ordinal < resumedRows) {
                return;
            }

            try {
                if (writer == null) {
                    path = Files.createTempFile("hub-shard-", ".parquet");
                    writer = files.writer(path);
                }

                var sample = converter.convert(raw, options, modality, ordinal);

                if (!ids.add(sample.getId())) {
                    throw new HubException(
                            ErrorCode.INVALID_PAYLOAD,
                            "IMPORT_DUPLICATE_SAMPLE:line=" + (ordinal + 1));
                }

                long size = converter.encode(sample).getBytes(StandardCharsets.UTF_8).length;
                normalizedBytes += size;
                batchBytes += size;

                if (normalizedBytes > 512L * 1024 * 1024) {
                    throw new HubException(ErrorCode.INVALID_PAYLOAD, "IMPORT_EXPANSION_LIMIT");
                }
                writer.write(files.record(sample));
                batch.add(
                        new DatasetSampleIndex(
                                sample.getId(),
                                ordinal,
                                sample.getSplit(),
                                converter.fingerprint(sample),
                                shardIndex,
                                batch.size()));
                rows = ordinal + 1;

                if (batch.size() == 1000 || batchBytes >= 8 * 1024 * 1024) {
                    flush();
                }
            } catch (HubException exception) {
                throw exception;
            } catch (Exception exception) {
                throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "IMPORT_WRITE_FAILED");
            }
        }

        /** 在真实对象写入后原子推进分片目录与断点。 */
        private void flush() {
            if (batch.isEmpty()) {
                return;
            }

            var dataset = (String) lease.getPayload().get("datasetId");
            var version = (String) lease.getPayload().get("versionId");
            var key =
                    store.prefix(lease.getProjectId(), dataset, version)
                            + "attempt-"
                            + lease.getAttempt()
                            + "/"
                            + UUID.randomUUID()
                            + ".parquet";
            String objectVersion = null;
            boolean committed = false;

            try {
                writer.close();
                writer = null;
                objectVersion = store.put(key, path);
                var shard =
                        new DatasetShard(
                                shardIndex, key, objectVersion, batch.size(), Files.size(path));
                // 普通导入没有冻结的脱敏算子引用，不产生自动证据，只能走人工确认。
                observed =
                        transactions.append(
                                lease,
                                shard,
                                List.copyOf(batch),
                                (int) Math.min(99, rows * 100 / total),
                                normalizedBytes,
                                null);
                committed = true;
                shardIndex++;
                batch.clear();
                ids.clear();
                batchBytes = 0;
                Files.deleteIfExists(path);
                path = null;
            } catch (HubException exception) {
                throw exception;
            } catch (Exception exception) {
                throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "IMPORT_WRITE_FAILED");
            } finally {
                if (!committed && objectVersion != null) {
                    removeQuietly(key, objectVersion);
                }
            }
        }

        /**
         * 关闭尚未提交的本机分片，不改变持久化断点。
         *
         * @throws Exception 流或临时文件无法关闭。
         */
        @Override
        public void close() throws Exception {
            try {
                if (writer != null) {
                    writer.close();
                }
            } finally {
                if (path != null) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }
}
