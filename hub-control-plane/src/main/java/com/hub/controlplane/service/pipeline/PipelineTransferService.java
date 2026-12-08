package com.hub.controlplane.service.pipeline;

import com.hub.controlplane.converter.dataset.DatasetConverter;
import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.controlplane.converter.registry.PluginConverter;
import com.hub.controlplane.converter.task.TaskConverter;
import com.hub.controlplane.entity.dataset.DatasetVersionEntity;
import com.hub.controlplane.entity.dataset.LineageEntity;
import com.hub.controlplane.infrastructure.DatasetObjectStore;
import com.hub.controlplane.mapper.dataset.DatasetMapper;
import com.hub.controlplane.mapper.registry.PluginMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.dataset.DatasetFiles;
import com.hub.controlplane.service.dataset.DatasetImportTransactions;
import com.hub.controlplane.service.dataset.DatasetSampleReader;
import com.hub.controlplane.service.dataset.PrivacyEvidenceAggregate;
import com.hub.controlplane.service.dataset.PrivacyEvidenceDerivation;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.registry.PluginSchemaValidator;
import com.hub.controlplane.service.registry.PluginService;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.controlplane.service.task.TaskService;
import com.hub.core.bo.dataset.DatasetSampleIndex;
import com.hub.core.bo.dataset.DatasetVersionRow;
import com.hub.core.bo.task.TaskRow;
import com.hub.core.dto.pipeline.PipelineAppendRequest;
import com.hub.core.dto.pipeline.PipelineCompleteRequest;
import com.hub.core.dto.pipeline.PipelineSubmitRequest;
import com.hub.core.dto.task.TaskSubmitRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.ManagedStatus;
import com.hub.core.enums.Permission;
import com.hub.core.enums.PluginExecutionService;
import com.hub.core.enums.PluginKind;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.infra.security.PipelinePrivacyProof;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.pipeline.PipelineInputVO;
import com.hub.core.vo.registry.PluginVO;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 控制面拥有的流水线输入授权、真实产物验证及新版本事务，不操作加工服务数据库。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class PipelineTransferService {

    /** 当前项目授权。 */
    private final ProjectAccessService access;

    /** 统一预算与租约状态机。 */
    private final TaskService tasks;

    /** 本服务版本与目录。 */
    private final DatasetMapper datasets;

    /** 冻结插件引用访问。 */
    private final PluginService plugins;

    /** 后台经过任务主体授权的插件元数据。 */
    private final PluginMapper pluginRows;

    /** 服务端离线参数校验。 */
    private final PluginSchemaValidator schemas;

    /** 真实私有对象存储。 */
    private final DatasetObjectStore store;

    /** 固定分片解码器。 */
    private final DatasetFiles files;

    /** 规范化目录指纹。 */
    private final DatasetSampleConverter converter;

    /** 已有分片短事务及完整版本指纹。 */
    private final DatasetImportTransactions imports;

    /** 在短事务内确认租约，随后读取不可变分片，避免持有项目锁执行网络 IO。 */
    private final TransactionTemplate transactions;

    /** 终态确认仍要求项目和精确租约摘要。 */
    private final TaskMapper taskRows;

    /** 不落盘新版本的有界输入预览。 */
    private final DatasetSampleReader reader;

    /**
     * 原子创建真实任务、草稿及父血缘；跨服务请求以已持久化运行 ID 幂等。
     *
     * @param projectId 项目。
     * @param request 已持久化运行及固定输入。
     * @return 控制面预算任务。
     */
    @Transactional
    public TaskRunVO submit(String projectId, PipelineSubmitRequest request) {
        access.require(projectId, Permission.PIPELINE_WRITE, true);
        access.require(projectId, Permission.DATASET_WRITE);
        var input = inputVersion(projectId, request.getDatasetId(), request.getDatasetVersionId());
        split(input.getView().getSplits(), input.getView().getSampleCount());
        var registeredVersions = new LinkedHashMap<String, String>();
        for (var reference : request.getPluginReferences()) {
            var plugin = plugins.reference(projectId, reference);
            requireOperator(plugin);

            if (PipelinePrivacyProof.OPERATOR_ID.equals(plugin.getPluginId())) {
                registeredVersions.put(reference, plugin.getVersion());
            }
        }
        var payload = new LinkedHashMap<String, Object>();
        payload.put("pipelineRunId", request.getRunId());
        payload.put("pipelineId", request.getPipelineId());
        payload.put("datasetId", request.getDatasetId());
        payload.put("inputVersionId", request.getDatasetVersionId());
        payload.put("versionId", request.getRunId());
        payload.put("definitionHash", request.getDefinitionHash());
        payload.put("pluginReferences", request.getPluginReferences());

        var draft = datasets.version(projectId, request.getDatasetId(), request.getRunId(), false);
        bindPrivacyCoverage(projectId, request, registeredVersions, draft.orElse(null), payload);
        var task =
                tasks.submit(
                        projectId,
                        "pipeline:" + request.getRunId(),
                        new TaskSubmitRequest(
                                TaskType.PIPELINE,
                                "流水线 " + request.getPipelineId(),
                                payload,
                                request.getStorageBytes(),
                                request.getTokenBudget()));

        if (draft.isEmpty() && datasets.version(projectId, request.getDatasetId(), request.getRunId(), false).isEmpty()) {
            datasets.insertDraft(
                    projectId,
                    DatasetVersionEntity.builder()
                            .id(request.getRunId())
                            .projectId(projectId)
                            .datasetId(request.getDatasetId())
                            .version("pipeline-" + request.getRunId())
                            .schemaJson("{}")
                            .importTaskId(task.getId())
                            .build());
            datasets.insertLineage(
                    projectId,
                    LineageEntity.builder()
                            .id(UUID.randomUUID().toString())
                            .projectId(projectId)
                            .parentVersionId(request.getDatasetVersionId())
                            .childVersionId(request.getRunId())
                            .operatorVersion("pipeline@" + request.getDefinitionHash())
                            .runId(request.getRunId())
                            .build());
            datasets.touch(projectId, request.getDatasetId());
        }

        return task;
    }

    /**
     * 向当前租约返回固定输入与输出目录，禁止 Worker 指定任意版本。
     *
     * @param projectId 项目。
     * @param taskId 真实任务。
     * @param leaseToken 当前代次随机租约。
     * @return 已授权不可变输入。
     */
    public PipelineInputVO input(
            String projectId,
            String taskId,
            String leaseToken) {
        return transactions.execute(
                status -> {
                    var task = lease(projectId, taskId, leaseToken);
                    var dataset = (String) task.getPayload().get("datasetId");
                    var version =
                            inputVersion(
                                    projectId,
                                    dataset,
                                    (String) task.getPayload().get("inputVersionId"));

                    return new PipelineInputVO(
                            dataset,
                            version.getView(),
                            split(
                                    version.getView().getSplits(),
                                    version.getView().getSampleCount()),
                            version.getModality(),
                            store.bucket(),
                            store.prefix(
                                    projectId,
                                    dataset,
                                    (String) task.getPayload().get("versionId")),
                            DatasetConverter.shards(
                                    datasets.shards(projectId, version.getView().getId())));
                });
    }

    /**
     * 验证已提交节点所绑定的项目算子仍启用；实际部署身份由加工执行器再次核对。
     *
     * @param projectId 项目。
     * @param taskId 真实任务。
     * @param reference 冻结算子引用。
     * @param leaseToken 当前代次租约。
     * @return 启用中的固定算子契约。
     */
    public PluginVO plugin(
            String projectId,
            String taskId,
            String reference,
            String leaseToken) {
        return transactions.execute(
                status -> {
                    var task = lease(projectId, taskId, leaseToken);

                    if (!(task.getPayload().get("pluginReferences") instanceof List<?> ids)
                            || !ids.contains(reference)) {
                        throw new HubException(ErrorCode.FORBIDDEN, "算子不属于当前任务冻结图");
                    }

                    var plugin =
                            PluginConverter.view(pluginRows.find(projectId, reference))
                                    .orElseThrow(
                                            () -> new HubException(ErrorCode.NOT_FOUND, "任务算子不存在"));
                    requireOperator(plugin);

                    return plugin;
                });
    }

    /**
     * 服务端通过已登记的真实插件 Schema 校验节点配置。
     *
     * @param projectId 项目。
     * @param reference 插件引用。
     * @param parameters 参数对象。
     * @return 校验通过的固定元信息。
     */
    public PluginVO validate(
            String projectId,
            String reference,
            Map<String, Object> parameters) {
        access.require(projectId, Permission.PIPELINE_WRITE);
        var plugin = plugins.reference(projectId, reference);
        requireOperator(plugin);

        if (!schemas.validate(plugin.getConfigSchema(), parameters).isValid()) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "节点配置不满足已登记算子 Schema");
        }

        return plugin;
    }

    /**
     * 为提交与预览验证完整发布版本的模态、分区和固定输入目录。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 固定版本。
     * @return 已授权输入元数据，不包含对象访问凭证。
     */
    public PipelineInputVO descriptor(
            String projectId,
            String datasetId,
            String versionId) {
        access.require(projectId, Permission.PIPELINE_WRITE);
        var value = inputVersion(projectId, datasetId, versionId);

        return new PipelineInputVO(
                datasetId,
                value.getView(),
                split(value.getView().getSplits(), value.getView().getSampleCount()),
                value.getModality(),
                store.bucket(),
                "",
                DatasetConverter.shards(datasets.shards(projectId, versionId)));
    }

    /**
     * 读取经过用户授权的已发布输入预览，至多一百条，不生成版本或预算任务。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 固定发布版本。
     * @return 最多一百条真实样本。
     */
    public List<DatasetSampleVO> preview(
            String projectId,
            String datasetId,
            String versionId) {
        access.require(projectId, Permission.PIPELINE_WRITE);
        var version = inputVersion(projectId, datasetId, versionId);
        split(version.getView().getSplits(), version.getView().getSampleCount());

        return reader.read(projectId, versionId, 0, 100);
    }

    /**
     * 校验已上传 Parquet 的真实行、分区和字节数，再以当前租约提交有界目录。
     *
     * @param projectId 项目。
     * @param taskId 真实任务。
     * @param request 精确对象版本及当前租约。
     * @return 已提交的任务观测。
     */
    public TaskRunVO append(
            String projectId,
            String taskId,
            PipelineAppendRequest request) {
        var input = input(projectId, taskId, request.getLeaseToken());
        var shard = request.getShard();

        if (shard.getIndex() < 0
                || shard.getSampleCount() != request.getSamples().size()
                || shard.getStorageBytes() <= 0
                || shard.getStorageBytes() > 128L * 1024 * 1024
                || !shard.getObjectKey().startsWith(input.getOutputPrefix())
                || shard.getObjectVersionId() == null) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "流水线产物目录不合法");
        }

        try {
            var path = Files.createTempFile("hub-pipeline-verify-", ".parquet");

            try {
                store.download(
                        shard.getObjectKey(), shard.getObjectVersionId(), path, 128L * 1024 * 1024);

                if (Files.size(path) != shard.getStorageBytes()) {
                    throw new HubException(ErrorCode.CONFLICT, "实际分片字节数不一致");
                }

                var actual = files.preview(path, IntStream.range(0, 1001).boxed().toList());

                if (actual.size() != request.getSamples().size()) {
                    throw new HubException(ErrorCode.CONFLICT, "实际分片数量不一致");
                }

                var indexes = new ArrayList<DatasetSampleIndex>();
                for (int index = 0; index < actual.size(); index++) {
                    var value = actual.get(index);
                    var claimed = request.getSamples().get(index);

                    if (value.getSplit() != input.getSplit()
                            || value.getModality() != input.getModality()
                            || !value.getId().equals(claimed.getSampleId())
                            || claimed.getRowIndex() != index
                            || claimed.getShardIndex() != shard.getIndex()) {
                        throw new HubException(ErrorCode.CONFLICT, "产物身份、模态或分区不一致");
                    }
                    indexes.add(
                            new DatasetSampleIndex(
                                    value.getId(),
                                    claimed.getOrdinal(),
                                    value.getSplit(),
                                    converter.fingerprint(value),
                                    shard.getIndex(),
                                    index));
                }
                var prior =
                        transactions.execute(
                                status -> {
                                    var task = lease(projectId, taskId, request.getLeaseToken());
                                    var existing =
                                            DatasetConverter.shards(
                                                    datasets.shards(
                                                            projectId,
                                                            (String)
                                                                    task.getPayload()
                                                                            .get("versionId")));

                                    if (shard.getIndex() < existing.size()) {
                                        var committed = existing.get(shard.getIndex());

                                        if (!committed.equals(shard)) {
                                            throw new HubException(ErrorCode.CONFLICT, "分片重放内容不一致");
                                        }

                                        return task.getView();
                                    }

                                    return null;
                                });

                if (prior != null) {
                    return prior;
                }

                return imports.append(
                        new TaskLeaseVO(
                                TaskRunVO.builder().id(taskId).build(),
                                projectId,
                                request.getLeaseToken(),
                                Map.of(),
                                0),
                        shard,
                        indexes,
                        99,
                        shard.getStorageBytes(),
                        privacyEvidence(projectId, taskId, request, path, actual));
            } finally {
                Files.deleteIfExists(path);
            }
        } catch (IOException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "流水线分片校验暂不可用");
        }
    }

    /**
     * 核验精确对象分片与当前代次的脱敏证明。标签只在证明有效后用于汇总计数。
     *
     * @param projectId 项目。
     * @param taskId 当前真实任务。
     * @param request 当前租约、精确对象身份及证明。
     * @param path 已从精确对象版本下载的分片。
     * @param samples 已由控制面下载并解码的分片样本。
     * @return 分片证据，任务不具备资格时为空。
     * @throws IOException 指纹计算无法读取分片。
     */
    private PrivacyEvidenceAggregate privacyEvidence(
            String projectId,
            String taskId,
            PipelineAppendRequest request,
            Path path,
            List<DatasetSampleVO> samples) throws IOException {
        var task = TaskConverter.row(taskRows.find(projectId, taskId, false)).orElseThrow();
        var payload = task.getPayload();
        if (task.getView().getType() != TaskType.PIPELINE
                || !Boolean.TRUE.equals(payload.get("privacyCoverageV1"))
                || !(payload.get("privacyOperatorVersion") instanceof String operatorVersion)
                || !(payload.get("versionId") instanceof String versionId)
                || !(payload.get("definitionHash") instanceof String definitionHash)) {
            return null;
        }

        var proof = request.getPrivacyProof();
        if (proof != null) {
            var expected = PipelinePrivacyProof.sign(
                    request.getLeaseToken(), task.getAttempt(), projectId, taskId, versionId,
                    definitionHash, request.getShard(), PipelinePrivacyProof.fingerprint(path));
            if (MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), proof.getBytes(StandardCharsets.UTF_8))) {
                return PrivacyEvidenceDerivation.aggregate(samples, PipelinePrivacyProof.OPERATOR_ID, operatorVersion, taskId);
            }
        }

        return new PrivacyEvidenceAggregate(false, 0L, PipelinePrivacyProof.OPERATOR_ID, operatorVersion, taskId);
    }

    /**
     * 冻结所有终点的脱敏资格；提交重试始终使用已落库协议，避免滚动升级改变原幂等输入。
     *
     * @param projectId 项目。
     * @param request 可信加工服务从冻结图提取的终点。
     * @param versions 引用与内置脱敏版本的对应。
     * @param draft 已存在的运行草稿，首次为空。
     * @param payload 即将提交的不可变任务载荷。
     */
    private void bindPrivacyCoverage(
            String projectId, PipelineSubmitRequest request, Map<String, String> versions,
            DatasetVersionEntity draft, Map<String, Object> payload) {
        if (draft != null && draft.getImportTaskId() != null) {
            var prior = TaskConverter.row(taskRows.find(projectId, draft.getImportTaskId(), false))
                    .map(TaskRow::getPayload).orElse(Map.of());
            for (var key : List.of("privacyOperatorId", "privacyOperatorVersion", "privacyCoverageV1")) {
                if (prior.containsKey(key)) {
                    payload.put(key, prior.get(key));
                }
            }
            return;
        }

        var outputs = request.getOutputPluginReferences();
        if (outputs == null || outputs.isEmpty()) {
            return;
        }
        if (!request.getPluginReferences().containsAll(outputs)) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "流水线输出节点插件未冻结");
        }
        var version = versions.get(outputs.getFirst());
        if (version != null && outputs.stream().allMatch(reference -> version.equals(versions.get(reference)))) {
            payload.put("privacyOperatorId", PipelinePrivacyProof.OPERATOR_ID);
            payload.put("privacyOperatorVersion", version);
            payload.put("privacyCoverageV1", true);
        }
    }

    /**
     * 在现有导入短事务中完成真实草稿、完整指纹与预算结算。
     *
     * @param projectId 项目。
     * @param taskId 真实任务。
     * @param request 真实清单与租约。
     * @return 完成后的真实任务。
     */
    public TaskRunVO complete(
            String projectId,
            String taskId,
            PipelineCompleteRequest request) {
        var current = status(projectId, taskId, request.getLeaseToken());

        if (current.getStatus() == TaskStatus.SUCCEEDED) {
            return current;
        }
        input(projectId, taskId, request.getLeaseToken());

        return imports.complete(
                new TaskLeaseVO(
                        TaskRunVO.builder().id(taskId).build(),
                        projectId,
                        request.getLeaseToken(),
                        Map.of(),
                        0),
                request.getManifestKey(),
                request.getManifestBytes());
    }

    /**
     * 供加工服务核对已持久化运行绑定的终态，不返回样本、冻结输入或秘密。
     *
     * @param projectId 项目。
     * @param taskId 任务。
     * @param runId 加工服务持久化的固定运行标识。
     * @return 当前真实任务状态。
     */
    public TaskRunVO state(
            String projectId,
            String taskId,
            String runId) {
        var value =
                TaskConverter.row(taskRows.find(projectId, taskId, false))
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "流水线任务不存在"));

        if (value.getView().getType() != TaskType.PIPELINE
                || runId == null
                || !runId.equals(value.getPayload().get("pipelineRunId"))) {
            throw new HubException(ErrorCode.FORBIDDEN, "任务不属于指定流水线运行");
        }

        return value.getView();
    }

    /**
     * 仅凭服务身份与已领取随机租约读取本项目任务，支持完成回报丢失后的终态核对。
     *
     * @param projectId 项目。
     * @param taskId 任务。
     * @param leaseToken 原始领取的随机租约。
     * @return 真实任务状态，不包含冻结输入或凭证。
     */
    public TaskRunVO status(
            String projectId,
            String taskId,
            String leaseToken) {
        var value =
                TaskConverter.row(taskRows.find(projectId, taskId, false))
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "流水线任务不存在"));

        if (value.getView().getType() != TaskType.PIPELINE
                || leaseToken == null
                || value.getLeaseHash() == null
                || !MessageDigest.isEqual(
                        value.getLeaseHash().getBytes(StandardCharsets.UTF_8),
                        TaskRules.digest(leaseToken).getBytes(StandardCharsets.UTF_8))) {
            throw new HubException(ErrorCode.FORBIDDEN, "流水线任务领取凭证不一致");
        }

        return value.getView();
    }

    /**
     * 在事务内核对服务任务归属、原主体权限及租约代次。
     *
     * @param projectId 项目。
     * @param taskId 任务。
     * @param token 租约。
     * @return 已锁定任务。
     */
    private TaskRow lease(
            String projectId,
            String taskId,
            String token) {
        var task = tasks.requireLease(projectId, taskId, token);

        if (task.getView().getType() != TaskType.PIPELINE
                || !(task.getPayload().get("pipelineRunId") instanceof String)) {
            throw new HubException(ErrorCode.FORBIDDEN, "任务不是受保护流水线运行");
        }

        return task;
    }

    /**
     * 校验当前项目发布输入，不能通过路径读取跨项目版本。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 固定输入。
     * @return 完整发布版本。
     */
    private DatasetVersionRow inputVersion(
            String projectId,
            String datasetId,
            String versionId) {
        var version =
                DatasetConverter.row(datasets.version(projectId, datasetId, versionId, false))
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "输入版本不属于当前项目"));

        if (!"PUBLISHED".equals(version.getView().getStatus())
                || !version.getView().isImportComplete()) {
            throw new HubException(ErrorCode.CONFLICT, "流水线输入必须为已发布完整版本");
        }

        return version;
    }

    /**
     * 强制整个流水线仅处理输入的同一分区，不混合训练与评测数据。
     *
     * @param counts 版本分区计数。
     * @param total 完整样本数。
     * @return 唯一输入分区。
     */
    private DataSplit split(Map<String, Long> counts, long total) {
        for (var value : DataSplit.values()) {
            if (total > 0 && counts.getOrDefault(value.name(), 0L) == total) {
                return value;
            }
        }
        throw new HubException(ErrorCode.INVALID_PAYLOAD, "流水线输入必须只包含一个分区");
    }

    /**
     * 限制为当前加工服务部署并启用的算子，不接受评测器或停用引用。
     *
     * @param plugin 固定登记元信息。
     */
    private void requireOperator(PluginVO plugin) {
        if (plugin.getKind() != PluginKind.OPERATOR
                || plugin.getExecutionService() != PluginExecutionService.PIPELINE
                || plugin.getStatus() != ManagedStatus.ACTIVE) {
            throw new HubException(ErrorCode.CONFLICT, "节点必须引用本项目启用的加工算子");
        }
    }
}
