package com.hub.pipeline.engine;

import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.dataset.DatasetSampleIndex;
import com.hub.core.bo.pipeline.PipelineBatchResult;
import com.hub.core.bo.pipeline.PipelineBatchSelection;
import com.hub.core.bo.pipeline.PipelineCheckpoint;
import com.hub.core.bo.pipeline.PipelineNodeState;
import com.hub.core.bo.pipeline.PipelineSnapshot;
import com.hub.core.dto.pipeline.PipelineAppendRequest;
import com.hub.core.dto.pipeline.PipelineCompleteRequest;
import com.hub.core.dto.pipeline.PipelineLeaseRequest;
import com.hub.core.dto.pipeline.PipelineNode;
import com.hub.core.dto.pipeline.PipelineRunRequest;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.pipeline.PipelineExecutionAdapter;
import com.hub.core.vo.pipeline.PipelineInputVO;
import com.hub.core.vo.registry.PluginVO;
import com.hub.infra.security.PipelinePrivacyProof;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.infra.security.AuthorizationProperties;
import com.hub.pipeline.config.PipelineExecutionProperties;
import com.hub.pipeline.entity.pipeline.PipelineRunEntity;
import com.hub.pipeline.entity.pipeline.PipelineSampleMarkerEntity;
import com.hub.pipeline.entity.pipeline.PipelineShardEntity;
import com.hub.pipeline.mapper.pipeline.PipelineRunMapper;
import com.hub.pipeline.operator.OperatorState;
import com.hub.pipeline.operator.synthetic.ModelCallMeter;
import com.hub.pipeline.operator.synthetic.SyntheticKind;
import com.hub.pipeline.service.pipeline.PipelineDagValidator;
import com.hub.pipeline.service.pipeline.PipelineJson;
import com.hub.pipeline.service.pipeline.PipelineRunTransactions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 本地真实流式执行后端：有界批次、Parquet 检查点、租约隔离及控制面新版本回写。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
@Slf4j
public class LocalPipelineExecutionAdapter implements PipelineExecutionAdapter {

    /** 不在预览中伪造的真实控制面协议。 */
    private final ControlPlaneClient control;

    /** 服务端内部身份。 */
    private final AuthorizationProperties authorization;

    /** 内存、输出与暂存资源边界。 */
    private final PipelineExecutionProperties properties;

    /** 本服务持久化元数据。 */
    private final PipelineRunMapper runs;

    /** 仅围绕本服务数据库写入的短事务。 */
    private final PipelineRunTransactions transactions;

    /** 统一图校验。 */
    private final PipelineDagValidator dag;

    /** 冻结快照和有界元数据。 */
    private final PipelineJson json;

    /** 真实部署算子调用器。 */
    private final PipelineOperatorRunner operators;

    /** 本服务实际 Parquet 与私有对象 IO。 */
    private final PipelineObjectIO objects;

    /** 独立于算子执行线程的租约续期。 */
    private final ScheduledExecutorService pipelineHeartbeatScheduler;

    /**
     * 声明已部署的本地执行后端身份。
     *
     * @return 唯一配置选择标识。
     */
    @Override
    public String id() {
        return "local";
    }

    /**
     * 在统一领取租约下执行冻结流水线，不重新读取可编辑定义。
     *
     * @param lease 控制面当前真实租约。
     */
    @Override
    public void execute(TaskLeaseVO lease) {
        if (lease.getTask().getType() != TaskType.PIPELINE
                || !(lease.getPayload().get("pipelineRunId") instanceof String runId)) {
            throw new HubException(ErrorCode.FORBIDDEN, "PIPELINE_BINDING_MISMATCH");
        }

        var row =
                runs.find(lease.getProjectId(), runId, false)
                        .orElseThrow(
                                () ->
                                        new HubException(
                                                ErrorCode.NOT_FOUND, "PIPELINE_RUN_NOT_FOUND"));
        var snapshot = json.read(row.getDefinitionSnapshot(), PipelineSnapshot.class);

        if (!json.hash(snapshot).equals(lease.getPayload().get("definitionHash"))) {
            throw new HubException(ErrorCode.CONFLICT, "PIPELINE_SNAPSHOT_MISMATCH");
        }
        transactions.bind(row.getProjectId(), row.getId(), lease.getTask().getId());
        row = transactions.claim(row.getProjectId(), row.getId(), lease.getAttempt());
        var execution = new Execution(lease, row, snapshot);
        execution.run();
    }

    /** 保存一次执行的有界状态和当前代次，所有远程观测串行化以防心跳覆盖新检查点。 */
    private final class Execution implements ModelCallMeter {

        /** 当前任务远程检查点中的未确认调用上界。 */
        private static final String PENDING_MODEL_CALL = "modelCallCeiling";

        /** 当前不可替换的全局租约。 */
        private final TaskLeaseVO lease;

        /** 本服务当前代次运行状态。 */
        private final PipelineRunEntity row;

        /** 运行提交时冻结的完整图。 */
        private final PipelineSnapshot snapshot;

        /** 本服务已经提交的节点检查点。 */
        private final PipelineCheckpoint checkpoint;

        /** 控制面冻结的模型 Token 预算。 */
        private final long tokenBudget;

        /** 最新控制面观测，不包含本地节点样本载荷。 */
        private final AtomicReference<TaskRunVO> observation;

        /** 同一任务心跳与产物提交保持先后顺序。 */
        private final Object remoteLock = new Object();

        /** 续租失败时立即停止新批次写入。 */
        private final AtomicBoolean lost = new AtomicBoolean();

        /** 当前运行的完整授权输入与受控产物前缀。 */
        private PipelineInputVO input;

        /** 所有已提交暂存分片的实际累积字节。 */
        private long stageBytes;

        /** 是否已经确认远程真实终态，只有此时才能清理全部本运行暂存。 */
        private boolean terminal;

        /**
         * 从持久化快照恢复一个当前代次执行，不保存浏览器身份。
         *
         * @param lease 当前真实全局租约。
         * @param row 当前加工服务运行。
         * @param snapshot 不可替换定义快照。
         */
        private Execution(
                TaskLeaseVO lease,
                PipelineRunEntity row,
                PipelineSnapshot snapshot) {
            this.lease = lease;
            this.row = row;
            this.snapshot = snapshot;
            this.observation = new AtomicReference<>(lease.getTask());
            this.checkpoint = json.read(row.getCheckpoint(), PipelineCheckpoint.class);
            this.tokenBudget =
                    Objects.requireNonNullElse(
                            json.read(row.getRequestPayload(), PipelineRunRequest.class)
                                    .getTokenBudget(),
                            0L);

            if (checkpoint.getNodes() == null) {
                checkpoint.setNodes(new LinkedHashMap<>());
            }
            this.stageBytes = runs.stageBytes(row.getProjectId(), row.getId());
        }

        /** 执行所有节点及最终去重汇合，终态回报丢失由状态核对补偿。 */
        private void run() {
            var heartbeat =
                    pipelineHeartbeatScheduler.scheduleAtFixedRate(
                            () -> {
                                try {
                                    renew();
                                } catch (Exception exception) {
                                    lost.set(true);
                                }
                            },
                            properties.getHeartbeatSeconds(),
                            properties.getHeartbeatSeconds(),
                            TimeUnit.SECONDS);

            try {
                if (observation.get().getCheckpoint().containsKey(PENDING_MODEL_CALL)) {
                    throw new HubException(ErrorCode.CONFLICT, "PIPELINE_MODEL_OUTCOME_UNKNOWN");
                }
                input =
                        control.pipelineInput(
                                token(),
                                row.getProjectId(),
                                lease.getTask().getId(),
                                new PipelineLeaseRequest(lease.getLeaseToken()));
                var nodes = dag.order(snapshot.getDefinition());
                for (var node : nodes) {
                    active();
                    var current =
                            control.pipelinePlugin(
                                    token(),
                                    row.getProjectId(),
                                    lease.getTask().getId(),
                                    node.getPluginId(),
                                    lease.getLeaseToken());
                    var frozen = snapshot.getPlugins().get(node.getId());

                    if (!current.getFingerprint().equals(frozen.getFingerprint())
                            || !current.getVersion().equals(frozen.getVersion())) {
                        throw new HubException(ErrorCode.CONFLICT, "PIPELINE_PLUGIN_DRIFT");
                    }

                    var parents =
                            snapshot.getDefinition().getEdges().stream()
                                    .filter(edge -> edge.getTarget().equals(node.getId()))
                                    .map(edge -> edge.getSource())
                                    .sorted()
                                    .toList();
                    var source =
                            parents.isEmpty()
                                    ? sourceShards()
                                    : parents.stream()
                                            .flatMap(
                                                    parent ->
                                                            runs
                                                                    .shards(
                                                                            row.getProjectId(),
                                                                            row.getId(),
                                                                            parent)
                                                                    .stream())
                                            .toList();
                    process(
                            node.getId(),
                            node,
                            frozen,
                            source,
                            parents.isEmpty() ? input.getBucket() : objects.bucket());
                }
                var sinks = PipelineOutputTopology.sinks(snapshot.getDefinition());
                boolean privacyCovered = operators.providesPrivacyCoverage(snapshot, sinks);
                var source =
                        sinks.stream()
                                .map(PipelineNode::getId)
                                .flatMap(
                                        nodeId ->
                                                runs
                                                        .shards(
                                                                row.getProjectId(),
                                                                row.getId(),
                                                                nodeId)
                                                        .stream())
                                .toList();
                process("__output", null, null, source, objects.bucket());
                output(privacyCovered);
            } catch (Exception exception) {
                fail(exception);
            } finally {
                heartbeat.cancel(false);

                if (terminal) {
                    objects.cleanup(row.getProjectId(), row.getId());
                }
            }
        }

        /**
         * 将控制面只读输入目录转换为本次流式读取定位。
         *
         * @return 固定对象版本目录。
         */
        private List<PipelineShardEntity> sourceShards() {
            return input.getShards().stream()
                    .map(
                            shard ->
                                    new PipelineShardEntity(
                                            row.getProjectId(),
                                            row.getId(),
                                            "input",
                                            shard.getIndex(),
                                            shard.getObjectKey(),
                                            shard.getObjectVersionId(),
                                            shard.getSampleCount(),
                                            shard.getStorageBytes()))
                    .toList();
        }

        /**
         * 从已提交输入序号恢复当前节点；每批真实对象与目录检查点原子关联。
         *
         * @param nodeId 当前实际节点或最终汇合边界。
         * @param node 当前冻结算子节点，最终汇合时为空。
         * @param binding 当前冻结插件，最终汇合时为空。
         * @param source 已完成上游的实际分片。
         * @param bucket 上游固定对象桶。
         */
        private void process(
                String nodeId,
                PipelineNode node,
                PluginVO binding,
                List<PipelineShardEntity> source,
                String bucket) {
            var state =
                    checkpoint
                            .getNodes()
                            .computeIfAbsent(
                                    nodeId,
                                    key -> new PipelineNodeState(0, 0, 0, 0, 0, 0, "RUNNING"));

            if ("SUCCEEDED".equals(state.getStatus())) {
                return;
            }

            int batchLimit =
                    node != null && SyntheticKind.includes(binding.getPluginId())
                            ? Math.min(properties.getBatchSize(), 333)
                            : properties.getBatchSize();
            var batch = new ArrayList<DataSample>();
            long[] position = {0};
            for (var shard : source) {
                active();

                if (position[0] + shard.getSampleCount() <= state.getInputOffset()) {
                    position[0] += shard.getSampleCount();
                    continue;
                }
                objects.read(
                        bucket,
                        shard,
                        input.getVersion().getId(),
                        value -> {
                            active();

                            if (value.getSplit() != input.getSplit()
                                    || value.getModality() != input.getModality()) {
                                throw new HubException(
                                        ErrorCode.INVALID_PAYLOAD, "PIPELINE_PARTITION_MISMATCH");
                            }
                            if (position[0]++ < state.getInputOffset()) {
                                return;
                            }
                            batch.add(value);

                            if (batch.size() >= batchLimit) {
                                flush(nodeId, node, binding, state, List.copyOf(batch));
                                batch.clear();
                            }
                        });
            }
            if (!batch.isEmpty()) {
                flush(nodeId, node, binding, state, List.copyOf(batch));
            }
            state.setStatus("SUCCEEDED");
            row.setProgress(
                    Math.max(
                            row.getProgress(),
                            (int)
                                    Math.min(
                                            90,
                                            checkpoint.getNodes().values().stream()
                                                            .filter(
                                                                    value ->
                                                                            "SUCCEEDED"
                                                                                    .equals(
                                                                                            value
                                                                                                    .getStatus()))
                                                            .count()
                                                    * 90
                                                    / (snapshot.getDefinition().getNodes().size()
                                                            + 1))));
            renew();
            transactions.checkpoint(row, checkpoint, null, nodeId, List.of(), List.of());
        }

        /**
         * 提交一个有界真实处理批次，汇合重复身份仅允许相同内容。
         *
         * @param nodeId 当前节点。
         * @param node 固定算子定义。
         * @param binding 冻结部署绑定。
         * @param state 当前已提交节点统计。
         * @param batch 本批次原始上游输入。
         */
        private void flush(
                String nodeId,
                PipelineNode node,
                PluginVO binding,
                PipelineNodeState state,
                List<DataSample> batch) {
            active();
            long started = System.nanoTime();
            var selected = select(nodeId, "INPUT", batch);
            var operatorState = new OperatorState(runs, row.getProjectId(), row.getId(), nodeId);
            long previousTokens = observation.get().getTokens();
            var result =
                    node == null
                            ? new PipelineBatchResult(selected.getSamples(), 0)
                            : operators.apply(
                                    row.getProjectId(),
                                    row.getId(),
                                    input.getVersion().getId(),
                                    node,
                                    binding,
                                    selected.getSamples(),
                                    operatorState,
                                    this);
            var output = select(nodeId, "OUTPUT", result.getSamples());

            if (state.getOutputCount() + output.getSamples().size() > properties.getMaxRows()) {
                throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_ROW_LIMIT");
            }

            PipelineShardEntity shard = null;

            try {
                if (!output.getSamples().isEmpty()) {
                    shard =
                            objects.write(
                                    row.getProjectId(),
                                    row.getId(),
                                    nodeId,
                                    state.getShardCount(),
                                    output.getSamples());

                    if (stageBytes + shard.getStorageBytes() > properties.getMaxStageBytes()) {
                        throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_STAGE_LIMIT");
                    }
                }
                renew();
                state.setInputOffset(state.getInputOffset() + batch.size());
                state.setInputCount(state.getInputCount() + batch.size());
                state.setOutputCount(state.getOutputCount() + output.getSamples().size());
                state.setFilteredCount(
                        state.getFilteredCount()
                                + result.getFilteredCount()
                                + batch.size()
                                - selected.getSamples().size()
                                + result.getSamples().size()
                                - output.getSamples().size());
                state.setElapsedMillis(
                        state.getElapsedMillis() + (System.nanoTime() - started) / 1_000_000);
                state.setTokens(state.getTokens() + observation.get().getTokens() - previousTokens);

                if (shard != null) {
                    state.setShardCount(state.getShardCount() + 1);
                }
                transactions.checkpoint(
                        row,
                        checkpoint,
                        shard,
                        nodeId,
                        markers(selected),
                        markers(output),
                        operatorState.writes());

                if (shard != null) {
                    stageBytes += shard.getStorageBytes();
                }
            } catch (RuntimeException exception) {
                if (shard != null) {
                    var pending = shard;

                    try {
                        if (runs.shards(row.getProjectId(), row.getId(), nodeId).stream()
                                .noneMatch(
                                        value ->
                                                value.getObjectVersionId()
                                                        .equals(pending.getObjectVersionId()))) {
                            objects.remove(pending);
                        }
                    } catch (Exception ignored) {
                        /* 目录结果不确定时保留对象，避免删除已经提交的检查点。 */
                    }
                }
                throw exception;
            }
        }

        /**
         * 在当前有界批次及数据库轻量目录中去重，拒绝相同身份的冲突内容。
         *
         * @param nodeId 当前节点。
         * @param phase 固定输入或输出边界。
         * @param values 有界真实样本。
         * @return 待提交的新样本与轻量摘要。
         */
        private PipelineBatchSelection select(
                String nodeId,
                String phase,
                List<DataSample> values) {
            if (values.isEmpty()) {
                return new PipelineBatchSelection(List.of(), Map.of());
            }

            var existing = new HashMap<String, String>();
            runs.markers(
                            row.getProjectId(),
                            row.getId(),
                            nodeId,
                            phase,
                            values.stream().map(DataSample::getSampleId).distinct().toList())
                    .forEach(value -> existing.put(value.getSampleId(), value.getContentHash()));
            var unique = new LinkedHashMap<String, DataSample>();
            var hashes = new LinkedHashMap<String, String>();
            for (var value : values) {
                var signature = objects.signature(value);
                var old =
                        existing.containsKey(value.getSampleId())
                                ? existing.get(value.getSampleId())
                                : hashes.get(value.getSampleId());

                if (old != null) {
                    if (!old.equals(signature)) {
                        throw new HubException(ErrorCode.CONFLICT, "PIPELINE_SAMPLE_ID_CONFLICT");
                    }
                } else {
                    unique.put(value.getSampleId(), value);
                    hashes.put(value.getSampleId(), signature);
                }
            }

            return new PipelineBatchSelection(List.copyOf(unique.values()), hashes);
        }

        /**
         * 将业务选择结果转换为仅属于加工服务的数据库摘要实体。
         *
         * @param value 当前有界选择。
         * @return 不携带正文的待提交目录。
         */
        private List<PipelineSampleMarkerEntity> markers(PipelineBatchSelection value) {
            return value.getMarkers().entrySet().stream()
                    .map(entry -> new PipelineSampleMarkerEntity(entry.getKey(), entry.getValue()))
                    .toList();
        }

        /**
         * 核对整个产物预算，逐分片回写当前租约并生成完整草稿指纹。
         *
         * @param privacyCovered 最终汇合的每个终点是否由真实内置脱敏算子收尾。
         */
        private void output(boolean privacyCovered) {
            var shards = runs.shards(row.getProjectId(), row.getId(), "__output");

            if (shards.isEmpty()) {
                throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_EMPTY_OUTPUT");
            }

            String definitionHash = json.hash(snapshot);
            var manifest =
                    Map.<String, Object>of(
                            "projectId",
                            row.getProjectId(),
                            "datasetId",
                            input.getDatasetId(),
                            "versionId",
                            row.getId(),
                            "runId",
                            row.getId(),
                            "definitionHash",
                            definitionHash,
                            "rows",
                            checkpoint.getNodes().get("__output").getOutputCount(),
                            "shards",
                            shards.size());
            var request = json.read(row.getRequestPayload(), PipelineRunRequest.class);

            if (shards.stream().mapToLong(PipelineShardEntity::getStorageBytes).sum()
                            + objects.manifestSize(manifest)
                    > request.getStorageBytes()) {
                throw new HubException(ErrorCode.QUOTA_EXCEEDED, "PIPELINE_OUTPUT_BUDGET_EXCEEDED");
            }

            var current = observation.get();
            long ordinal = ((Number) current.getCheckpoint().getOrDefault("rows", 0)).longValue();
            int committed = ((Number) current.getCheckpoint().getOrDefault("shards", 0)).intValue();
            for (var shard : shards) {
                if (shard.getIndex() < committed) {
                    continue;
                }
                active();
                var key =
                        input.getOutputPrefix()
                                + "attempt-"
                                + lease.getAttempt()
                                + "/part-"
                                + shard.getIndex()
                                + "-"
                                + UUID.randomUUID()
                                + ".parquet";
                var copied = objects.copy(shard, input.getBucket(), key);
                var indexes = new ArrayList<DatasetSampleIndex>();
                long base = ordinal;
                var fingerprint = objects.read(
                        objects.bucket(),
                        shard,
                        input.getVersion().getId(),
                        sample ->
                                indexes.add(
                                        new DatasetSampleIndex(
                                                sample.getSampleId(),
                                                base + indexes.size(),
                                                sample.getSplit(),
                                                null,
                                                shard.getIndex(),
                                                indexes.size())),
                        privacyCovered);
                var proof = fingerprint == null ? null : PipelinePrivacyProof.sign(
                        lease.getLeaseToken(), lease.getAttempt(), row.getProjectId(),
                        lease.getTask().getId(), row.getId(), definitionHash, copied, fingerprint);
                synchronized (remoteLock) {
                    active();
                    observation.set(
                            control.pipelineAppend(
                                    token(),
                                    row.getProjectId(),
                                    lease.getTask().getId(),
                                    new PipelineAppendRequest(
                                            lease.getLeaseToken(), copied, indexes, proof)));
                }
                ordinal += shard.getSampleCount();
            }
            var manifestKey =
                    input.getOutputPrefix() + "attempt-" + lease.getAttempt() + "/manifest.json";
            var bytes = objects.manifest(input.getBucket(), manifestKey, manifest);
            synchronized (remoteLock) {
                active();
                var completed =
                        control.pipelineComplete(
                                token(),
                                row.getProjectId(),
                                lease.getTask().getId(),
                                new PipelineCompleteRequest(
                                        lease.getLeaseToken(), manifestKey, bytes));
                observation.set(completed);
                transactions.reconcile(row.getProjectId(), row.getId(), completed);
                terminal = true;
            }
        }

        /** 串行续租并保留控制面最新检查点和真实累计消耗，禁止心跳将分片进度回退。 */
        private void renew() {
            synchronized (remoteLock) {
                active();
                var view = observation.get();

                if (view.getStatus() != TaskStatus.RUNNING) {
                    return;
                }
                observe(view, view.getCheckpoint(), view.getTokens());
            }
        }

        /** {@inheritDoc} */
        @Override
        public void begin(long ceiling) {
            synchronized (remoteLock) {
                active();
                var current = observation.get();

                if (current.getCheckpoint().containsKey(PENDING_MODEL_CALL)) {
                    throw new HubException(ErrorCode.CONFLICT, "PIPELINE_MODEL_OUTCOME_UNKNOWN");
                }
                if (ceiling < 1 || ceiling > tokenBudget - current.getTokens()) {
                    throw new HubException(
                            ErrorCode.INVALID_PAYLOAD, "PIPELINE_MODEL_BUDGET_EXCEEDED");
                }

                var state = new LinkedHashMap<>(current.getCheckpoint());
                state.put(PENDING_MODEL_CALL, ceiling);
                observe(current, state, current.getTokens());
            }
        }

        /** {@inheritDoc} */
        @Override
        public void complete(long tokens) {
            synchronized (remoteLock) {
                var current = observation.get();
                var state = new LinkedHashMap<>(current.getCheckpoint());

                if (!(state.remove(PENDING_MODEL_CALL) instanceof Number ceiling)
                        || tokens < 0
                        || tokens > ceiling.longValue()) {
                    throw new HubException(ErrorCode.CONFLICT, "PIPELINE_MODEL_USAGE_INVALID");
                }
                // 即使已请求取消，已经发生的调用仍要在终态前记账。
                observe(current, state, current.getTokens() + tokens);
            }
        }

        /**
         * 使用当前租约提交真实累计用量及远程断点。
         *
         * @param previous 最近一次控制面观测。
         * @param state 有界检查点。
         * @param tokens 真实累计 Token 数。
         */
        private void observe(
                TaskRunVO previous,
                Map<String, Object> state,
                long tokens) {
            var updated =
                    control.observeTask(
                            token(),
                            row.getProjectId(),
                            lease.getTask().getId(),
                            new TaskUpdateRequest(
                                    lease.getLeaseToken(),
                                    TaskStatus.RUNNING,
                                    Math.max(previous.getProgress(), row.getProgress()),
                                    state,
                                    previous.getStorageBytes(),
                                    tokens,
                                    previous.getCost(),
                                    null));
            observation.set(updated);

            if (updated.isCancelRequested()) {
                throw new HubException(ErrorCode.CONFLICT, "PIPELINE_CANCELLED");
            }
        }

        /** 当前代次取消或续租失败后，不再继续处理或提交新批次。 */
        private void active() {
            if (lost.get() || Thread.currentThread().isInterrupted()) {
                throw new HubException(ErrorCode.CONFLICT, "PIPELINE_LEASE_LOST");
            }
            if (observation.get().isCancelRequested()) {
                throw new HubException(ErrorCode.CONFLICT, "PIPELINE_CANCELLED");
            }
        }

        /**
         * 只回报安全错误码；网络不确定时保留检查点等待租约重领或终态补偿。
         *
         * @param exception 本地执行或远程回报错误。
         */
        private void fail(Exception exception) {
            try {
                synchronized (remoteLock) {
                    var actual =
                            control.pipelineState(
                                    token(),
                                    row.getProjectId(),
                                    lease.getTask().getId(),
                                    row.getId());

                    if (!Set.of(TaskStatus.SUCCEEDED, TaskStatus.FAILED, TaskStatus.CANCELLED)
                            .contains(actual.getStatus())) {
                        String error =
                                exception instanceof HubException
                                                && exception.getMessage() != null
                                                && exception
                                                        .getMessage()
                                                        .matches("PIPELINE_[A-Z_]{1,60}")
                                        ? exception.getMessage()
                                        : "PIPELINE_EXECUTION_FAILED";
                        var status =
                                actual.isCancelRequested()
                                        ? TaskStatus.CANCELLED
                                        : TaskStatus.FAILED;
                        actual =
                                control.observeTask(
                                        token(),
                                        row.getProjectId(),
                                        lease.getTask().getId(),
                                        new TaskUpdateRequest(
                                                lease.getLeaseToken(),
                                                status,
                                                actual.getProgress(),
                                                actual.getCheckpoint(),
                                                actual.getStorageBytes(),
                                                actual.getTokens(),
                                                actual.getCost(),
                                                status == TaskStatus.FAILED ? error : null));
                    }
                    transactions.reconcile(row.getProjectId(), row.getId(), actual);
                    terminal = true;
                }
            } catch (Exception ignored) {
                log.debug("流水线未确认终态，保留检查点等待重新领取或状态补偿");
            }
        }

        /**
         * 仅读取服务端配置身份，不使用任何客户端传入的服务头。
         *
         * @return 真实服务密钥。
         */
        private String token() {
            return authorization.getInternalToken();
        }
    }
}
