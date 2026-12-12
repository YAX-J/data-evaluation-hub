package com.hub.controlplane.service.dataset;

import com.hub.controlplane.converter.dataset.DatasetConverter;
import com.hub.controlplane.converter.task.TaskConverter;
import com.hub.controlplane.entity.dataset.DatasetSampleIndexEntity;
import com.hub.controlplane.entity.dataset.DatasetShardEntity;
import com.hub.controlplane.entity.dataset.DatasetVersionEntity;
import com.hub.controlplane.entity.dataset.LineageEntity;
import com.hub.controlplane.infrastructure.DatasetObjectStore;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.controlplane.service.task.TaskService;
import com.hub.core.bo.dataset.DatasetSampleIndex;
import com.hub.core.bo.dataset.DatasetShard;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.dto.task.TaskSubmitRequest;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.model.LineageEdge;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 仅包围数据库状态变更的导入事务，不在上传源文件时长时间持有项目锁。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class DatasetImportTransactions {

    /** 任务状态机及预算绑定。 */
    private final TaskService tasks;

    /** 真实任务输入。 */
    private final TaskMapper taskRows;

    /** 版本及分片目录。 */
    private final DatasetMapper datasets;

    /** 同事务审计。 */
    private final ProjectMapper projects;

    /** 重新确认同步提交权限。 */
    private final ProjectAccessService access;

    /** 同步请求的创建者。 */
    private final AccountService accounts;

    /** 受控目录规则。 */
    private final DatasetObjectStore store;

    /** 完整目录摘要。 */
    private final DatasetFingerprint fingerprint;

    /** 血缘元数据校验，数据库继续保护完整图无环。 */
    private final DatasetVersionService versionRules;

    /**
     * 原子创建草稿、任务、父血缘和配额，重复提交返回原始任务。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param key 提交键。
     * @param request 真实源对象与预算。
     * @param options 导入选项。
     * @param feedbackSamples 回流来源样本，普通导入为空。
     * @return 原始或新任务。
     */
    @Transactional
    public TaskRunVO enqueue(
            String project,
            String dataset,
            String key,
            TaskSubmitRequest request,
            DatasetImportRequest options,
            List<String> feedbackSamples) {
        access.require(project, Permission.DATASET_WRITE, true);
        DatasetConverter.view(datasets.find(project, dataset))
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "数据集不存在"));

        if (options.getParentVersionId() != null) {
            var parent =
                    DatasetConverter.row(
                                    datasets.version(
                                            project, dataset, options.getParentVersionId(), false))
                            .orElseThrow(
                                    () -> new HubException(ErrorCode.NOT_FOUND, "父版本不属于当前数据集"));

            if (!parent.getView().getStatus().equals("PUBLISHED")) {
                throw new HubException(ErrorCode.CONFLICT, "父版本必须已经发布");
            }
        }

        var result = tasks.submit(project, key, request);
        var row = TaskConverter.row(taskRows.find(project, result.getId(), false)).orElseThrow();
        var version = (String) request.getPayload().get("versionId");

        if (version.equals(row.getPayload().get("versionId"))) {
            if (options.getParentVersionId() != null) {
                versionRules.validateLineage(
                        new LineageEdge(
                                project,
                                options.getParentVersionId(),
                                version,
                                "import@1",
                                result.getId()));
            }
            datasets.insertDraft(
                    project,
                    DatasetVersionEntity.builder()
                            .id(version)
                            .projectId(project)
                            .datasetId(dataset)
                            .version(options.getVersion())
                            .importTaskId(result.getId())
                            .schemaJson(
                                    options.getContract() == null
                                            ? "{}"
                                            : TaskRules.json(options.getContract()))
                            .build());

            if (options.getParentVersionId() != null) {
                datasets.insertLineage(
                        project,
                        LineageEntity.builder()
                                .id(UUID.randomUUID().toString())
                                .projectId(project)
                                .parentVersionId(options.getParentVersionId())
                                .childVersionId(version)
                                .runId(result.getId())
                                .operatorVersion("import@1")
                                .build());
            }
            if (request.getPayload().get("feedbackSourceVersion") instanceof String sourceVersion) {
                var source = DatasetConverter.row(datasets.version(project,
                        (String) request.getPayload().get("feedbackSourceDataset"), sourceVersion, false))
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "回流来源版本不存在"));
                if (!"PUBLISHED".equals(source.getView().getStatus())) {
                    throw new HubException(ErrorCode.CONFLICT, "回流来源必须已发布");
                }
                String evalTask = (String) request.getPayload().get("feedbackRunId");
                // 项目锁内只对新请求查重。相同幂等键已在上方恢复原任务，不会被误拒绝。
                var selection = new LinkedHashMap<String, String>();
                feedbackSamples.forEach(sample -> selection.put(sample, ""));
                if (selection.isEmpty()) {
                    throw new HubException(ErrorCode.INVALID_ARGUMENT, "回流样本不能为空");
                }
                var prior = datasets.feedbackProgress(project, evalTask, selection);
                if (prior.stream().anyMatch(attempt -> attempt.getImportStatus() != TaskStatus.FAILED
                        && attempt.getImportStatus() != TaskStatus.CANCELLED)) {
                    throw new HubException(ErrorCode.CONFLICT, "存在已回流或正在导入的样本，请刷新后重试");
                }
                datasets.insertFeedbackVersion(project, dataset, version, evalTask);
                datasets.insertFeedbackSamples(project, version, feedbackSamples);
                datasets.insertFeedbackLineage(project, LineageEntity.builder()
                        .id(UUID.randomUUID().toString()).projectId(project)
                        .parentVersionId(sourceVersion).childVersionId(version).operatorVersion("feedback@1")
                        .runId(evalTask).build(), TaskRules.json(request.getPayload().get("feedbackTags")));
            }
            datasets.touch(project, dataset);
            projects.audit(
                    project,
                    UUID.randomUUID().toString(),
                    accounts.current().getId(),
                    "DATASET_IMPORT_QUEUED",
                    version);
        }

        return result;
    }

    /**
     * 在版本目录与任务断点之间执行一次原子分片提交，旧租约无法插入任何元数据。
     *
     * <p>流水线分片在同一事务内累加脱敏执行证据；代价是一次同行的额外 UPDATE，分片数量有界。
     *
     * @param lease 当前领取。
     * @param shard 已写入的真实 S3 分片。
     * @param samples 有界目录。
     * @param progress 按总行数计算的实际进度。
     * @param normalizedBytes 跨恢复累计的规范化字节数。
     * @param privacy 当前分片聚合出的脱敏执行证据；普通导入为表示不处理的空引用。
     * @return 最新任务观测。
     */
    @Transactional
    public TaskRunVO append(
            TaskLeaseVO lease,
            DatasetShard shard,
            List<DatasetSampleIndex> samples,
            int progress,
            long normalizedBytes,
            PrivacyEvidenceAggregate privacy) {
        var task =
                tasks.requireLease(
                        lease.getProjectId(), lease.getTask().getId(), lease.getLeaseToken());
        var project = task.getProjectId();
        var dataset = (String) task.getPayload().get("datasetId");
        var version = (String) task.getPayload().get("versionId");
        var snapshot =
                DatasetConverter.row(datasets.version(project, dataset, version, true))
                        .orElseThrow();
        var existing = DatasetConverter.shards(datasets.shards(project, version));

        if (!Objects.equals(snapshot.getImportTaskId(), task.getView().getId())
                || snapshot.getView().isImportComplete()
                || !snapshot.getView().getStatus().equals("DRAFT")
                || shard.getIndex() != existing.size()
                || samples.isEmpty()
                || samples.size() > 1000
                || samples.size() != shard.getSampleCount()
                || samples.getFirst().getOrdinal() != snapshot.getView().getSampleCount()
                || !shard.getObjectKey()
                        .startsWith(
                                store.prefix(project, dataset, version)
                                        + "attempt-"
                                        + task.getAttempt()
                                        + "/")) {
            throw new HubException(ErrorCode.CONFLICT, "分片与版本或当前断点不一致");
        }

        var ids =
                new HashSet<>(
                        datasets.existingSampleIds(
                                project,
                                version,
                                samples.stream().map(DatasetSampleIndex::getSampleId).toList()));
        var duplicate =
                samples.stream()
                        .filter(sample -> ids.contains(sample.getSampleId()))
                        .mapToLong(sample -> sample.getOrdinal() + 1)
                        .findFirst()
                        .orElse(0);

        if (duplicate != 0) {
            throw new HubException(
                    ErrorCode.INVALID_PAYLOAD, "IMPORT_DUPLICATE_SAMPLE:line=" + duplicate);
        }
        datasets.insertShard(
                project,
                version,
                DatasetShardEntity.builder()
                        .projectId(project)
                        .versionId(version)
                        .index(shard.getIndex())
                        .objectKey(shard.getObjectKey())
                        .objectVersionId(shard.getObjectVersionId())
                        .sampleCount(shard.getSampleCount())
                        .storageBytes(shard.getStorageBytes())
                        .build());
        // 上方已验证一千条上界；单条 SQL 最多八千个绑定参数，不随数据集规模增长。
        datasets.append(
                project,
                version,
                samples.stream()
                        .map(
                                sample ->
                                        DatasetSampleIndexEntity.builder()
                                                .projectId(project)
                                                .versionId(version)
                                                .sampleId(sample.getSampleId())
                                                .ordinal(sample.getOrdinal())
                                                .split(sample.getSplit().name())
                                                .contentHash(sample.getContentHash())
                                                .shardIndex(shard.getIndex())
                                                .rowIndex(sample.getRowIndex())
                                                .build())
                        .toList());
        datasets.incrementCounts(
                project,
                version,
                samples.size(),
                samples.stream().filter(sample -> sample.getSplit() == DataSplit.TRAIN).count(),
                samples.stream().filter(sample -> sample.getSplit() == DataSplit.EVAL).count(),
                samples.stream().filter(sample -> sample.getSplit() == DataSplit.GOLD).count());

        if (privacy != null) {
            datasets.appendPrivacyEvidence(
                    project,
                    version,
                    privacy.getOperatorId(),
                    privacy.getOperatorVersion(),
                    privacy.getTaskId(),
                    privacy.isCovered(),
                    privacy.getRedactedCount());
        }
        var rows = snapshot.getView().getSampleCount() + samples.size();
        var bytes = task.getView().getStorageBytes() + shard.getStorageBytes();
        var checkpoint =
                Map.<String, Object>of(
                        "rows",
                        rows,
                        "shards",
                        shard.getIndex() + 1,
                        "bytes",
                        bytes,
                        "normalizedBytes",
                        normalizedBytes);

        return tasks.update(
                project,
                task.getView().getId(),
                new TaskUpdateRequest(
                        lease.getLeaseToken(),
                        TaskStatus.RUNNING,
                        progress,
                        checkpoint,
                        bytes,
                        task.getView().getTokens(),
                        task.getView().getCost(),
                        null));
    }

    /**
     * 在实际清单写入后原子完成草稿与任务，发布仍需人工复核。
     *
     * @param lease 当前领取。
     * @param manifestKey 真实清单对象键。
     * @param manifestBytes 清单字节数。
     * @return 已成功完成的任务。
     */
    @Transactional
    public TaskRunVO complete(
            TaskLeaseVO lease,
            String manifestKey,
            long manifestBytes) {
        var task =
                tasks.requireLease(
                        lease.getProjectId(), lease.getTask().getId(), lease.getLeaseToken());
        var dataset = (String) task.getPayload().get("datasetId");
        var version = (String) task.getPayload().get("versionId");
        var snapshot =
                DatasetConverter.row(datasets.version(task.getProjectId(), dataset, version, true))
                        .orElseThrow();

        if (!Objects.equals(snapshot.getImportTaskId(), task.getView().getId())
                || snapshot.getView().getSampleCount() == 0
                || snapshot.getView().isImportComplete()
                || !manifestKey.startsWith(store.prefix(task.getProjectId(), dataset, version))) {
            throw new HubException(ErrorCode.CONFLICT, "导入版本不能完成");
        }

        var hash = fingerprint.calculate(task.getProjectId(), version);
        boolean verifiedPrivacy = task.getView().getType() == TaskType.PIPELINE
                && Boolean.TRUE.equals(task.getPayload().get("privacyCoverageV1"));
        datasets.imported(task.getProjectId(), version, hash, store.uri(manifestKey), verifiedPrivacy);
        datasets.touch(task.getProjectId(), dataset);
        projects.audit(
                task.getProjectId(),
                UUID.randomUUID().toString(),
                task.getCreatedBy(),
                task.getView().getType() == TaskType.PIPELINE
                        ? "DATASET_PIPELINE_COMPLETED"
                        : "DATASET_IMPORT_COMPLETED",
                version);

        return tasks.completeImport(
                task.getProjectId(),
                task.getView().getId(),
                lease.getLeaseToken(),
                version,
                task.getView().getStorageBytes() + manifestBytes,
                task.getView().getCheckpoint());
    }
}
