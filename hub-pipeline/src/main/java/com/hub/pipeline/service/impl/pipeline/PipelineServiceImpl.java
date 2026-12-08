package com.hub.pipeline.service.impl.pipeline;

import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.pipeline.PipelineSnapshot;
import com.hub.pipeline.engine.PipelineOutputTopology;
import com.hub.core.dto.pipeline.PipelinePluginValidationRequest;
import com.hub.core.dto.pipeline.PipelineRunRequest;
import com.hub.core.dto.pipeline.PipelineSubmitRequest;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.pipeline.PipelineDryRunVO;
import com.hub.core.vo.pipeline.PipelineRunVO;
import com.hub.core.vo.pipeline.PipelineVO;
import com.hub.core.vo.registry.PluginVO;
import com.hub.pipeline.converter.pipeline.PipelineConverter;
import com.hub.pipeline.engine.LocalPipelineExecutor;
import com.hub.pipeline.entity.pipeline.PipelineDefinitionEntity;
import com.hub.pipeline.entity.pipeline.PipelineRunEntity;
import com.hub.pipeline.mapper.pipeline.PipelineDefinitionMapper;
import com.hub.pipeline.mapper.pipeline.PipelineRunMapper;
import com.hub.pipeline.operator.synthetic.SpringAiSyntheticModels;
import com.hub.pipeline.operator.synthetic.SyntheticKind;
import com.hub.pipeline.service.pipeline.PipelineDagValidator;
import com.hub.pipeline.service.pipeline.PipelineJson;
import com.hub.pipeline.service.pipeline.PipelineRequestAccess;
import com.hub.pipeline.service.pipeline.PipelineRunTransactions;
import com.hub.pipeline.service.pipeline.PipelineService;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 当前项目的图校验、真实插件绑定与跨服务持久化提交，远程任务在本地意图提交后创建。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class PipelineServiceImpl implements PipelineService {

    /** 服务层显式真实授权。 */
    private final PipelineRequestAccess access;

    /** 本服务拥有的定义。 */
    private final PipelineDefinitionMapper definitions;

    /** 本服务拥有的运行。 */
    private final PipelineRunMapper rows;

    /** 图完整性与确定性排序。 */
    private final PipelineDagValidator dag;

    /** 有界快照编码。 */
    private final PipelineJson json;

    /** 实体与核心视图转换。 */
    private final PipelineConverter converter;

    /** 本地意图及状态短事务。 */
    private final PipelineRunTransactions transactions;

    /** 唯一控制面契约客户端。 */
    private final ControlPlaneClient control;

    /** 本地执行器也提供无持久化的有界预览。 */
    private final LocalPipelineExecutor executor;

    /** 模型授权及部署绑定，提交前检查避免留下不可运行任务。 */
    private final SpringAiSyntheticModels models;

    /** {@inheritDoc} */
    @Override
    public PageVO<PipelineVO> list(
            String projectId,
            String query,
            int page,
            int pageSize) {
        access.require(projectId, false);

        if (query.length() > 200) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "名称关键词过长");
        }

        return new PageVO<>(
                definitions.list(projectId, query, pageSize, ((long) page - 1) * pageSize).stream()
                        .map(converter::view)
                        .toList(),
                definitions.count(projectId, query),
                page,
                pageSize);
    }

    /** {@inheritDoc} */
    @Override
    public PipelineVO get(String projectId, String id) {
        access.require(projectId, false);
        return converter.view(required(projectId, id, false));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public PipelineVO save(
            String projectId,
            String id,
            PipelineWriteRequest request) {
        access.require(projectId, true);
        dag.order(request);
        bindings(projectId, request);

        if (id == null) {
            if (request.getExpectedRevision() != null) {
                throw new HubException(ErrorCode.INVALID_ARGUMENT, "创建定义不接受已有修订号");
            }
            id = UUID.randomUUID().toString();
            definitions.insert(
                    projectId,
                    PipelineDefinitionEntity.builder()
                            .id(id)
                            .projectId(projectId)
                            .name(request.getName().trim())
                            .description(request.getDescription())
                            .definition(json.encode(request))
                            .build());
        } else {
            var current = required(projectId, id, true);

            if (request.getExpectedRevision() == null
                    || current.getRevision() != request.getExpectedRevision()) {
                throw new HubException(ErrorCode.CONFLICT, "流水线已被修改，请刷新后重试");
            }
            current.setName(request.getName().trim());
            current.setDescription(request.getDescription());
            current.setDefinition(json.encode(request));

            if (definitions.update(projectId, current) != 1) {
                throw new HubException(ErrorCode.CONFLICT, "流水线修订已变化");
            }
        }

        return converter.view(required(projectId, id, false));
    }

    /** {@inheritDoc} */
    @Override
    public PipelineRunVO submit(
            String projectId,
            String id,
            String key,
            PipelineRunRequest request) {
        var subject = access.require(projectId, true);

        if (key == null || key.isBlank() || key.length() > 128) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "缺少有效运行幂等键");
        }

        var normalized =
                new PipelineRunRequest(
                        request.getDatasetId(),
                        request.getDatasetVersionId(),
                        Objects.requireNonNullElse(request.getStorageBytes(), 104857600L),
                        request.getTokenBudget() != null && request.getTokenBudget() > 0
                                ? request.getTokenBudget()
                                : null);
        var hash = json.hash(normalized);
        var prior = rows.byKey(projectId, id, subject, key);
        PipelineRunEntity row;

        if (prior.isPresent()) {
            row = prior.get();

            if (!row.getRequestHash().equals(hash)) {
                throw new HubException(ErrorCode.CONFLICT, "同一提交键的运行输入不一致");
            }
            if (row.getTaskId() != null || !"QUEUED".equals(row.getStatus())) {
                return converter.run(row);
            }
        } else {
            var definition = required(projectId, id, false);
            var graph = json.read(definition.getDefinition(), PipelineWriteRequest.class);
            graph.setExpectedRevision(definition.getRevision());
            dag.order(graph);
            var snapshot = new PipelineSnapshot(graph, bindings(projectId, graph));
            var input =
                    control.pipelineDescriptor(
                            access.token(),
                            projectId,
                            access.cookie(),
                            normalized.getDatasetId(),
                            normalized.getDatasetVersionId());
            requireModelRun(snapshot, normalized, input.getSplit());
            row =
                    transactions.prepare(
                            projectId,
                            id,
                            subject,
                            key,
                            hash,
                            snapshot,
                            normalized,
                            input.getSplit());
        }

        // 控制面不可用时保留已提交运行意图；同键重试或已创建任务的 Worker 会完成绑定，不持久化浏览器凭证。
        var frozen = json.read(row.getDefinitionSnapshot(), PipelineSnapshot.class);
        var original = json.read(row.getRequestPayload(), PipelineRunRequest.class);
        var remote =
                control.pipelineSubmit(
                        access.token(),
                        projectId,
                        access.cookie(),
                        access.csrf(),
                        new PipelineSubmitRequest(
                                row.getId(),
                                id,
                                original.getDatasetId(),
                                original.getDatasetVersionId(),
                                json.hash(frozen),
                                frozen.getPlugins().values().stream()
                                        .map(PluginVO::getId)
                                        .distinct()
                                        .toList(),
                                PipelineOutputTopology.sinks(frozen.getDefinition()).stream()
                                        .map(node -> frozen.getPlugins().get(node.getId()).getId())
                                        .distinct()
                                        .toList(),
                                original.getStorageBytes(),
                                Objects.requireNonNullElse(original.getTokenBudget(), 0L)));

        return converter.run(transactions.bind(projectId, row.getId(), remote.getId()));
    }

    /** {@inheritDoc} */
    @Override
    public PageVO<PipelineRunVO> runs(
            String projectId,
            String id,
            int page,
            int pageSize) {
        access.require(projectId, false);
        required(projectId, id, false);

        return new PageVO<>(
                rows.list(projectId, id, pageSize, ((long) page - 1) * pageSize).stream()
                        .map(converter::run)
                        .toList(),
                rows.count(projectId, id),
                page,
                pageSize);
    }

    /** {@inheritDoc} */
    @Override
    public PipelineRunVO run(
            String projectId,
            String id,
            String runId) {
        access.require(projectId, false);
        required(projectId, id, false);
        var value =
                rows.find(projectId, runId, false)
                        .filter(row -> row.getPipelineId().equals(id))
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "运行不属于当前流水线"));

        return converter.run(value);
    }

    /** {@inheritDoc} */
    @Override
    public PipelineDryRunVO preview(
            String projectId,
            String id,
            PipelineRunRequest request) {
        access.require(projectId, true);
        var definition = required(projectId, id, false);
        var graph = json.read(definition.getDefinition(), PipelineWriteRequest.class);
        dag.order(graph);
        var snapshot = new PipelineSnapshot(graph, bindings(projectId, graph));

        if (snapshot.getPlugins().values().stream()
                .anyMatch(value -> SyntheticKind.includes(value.getPluginId()))) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "模型算子需要带 Token 预算的正式运行");
        }

        var samples =
                control.pipelinePreview(
                        access.token(),
                        projectId,
                        access.cookie(),
                        request.getDatasetId(),
                        request.getDatasetVersionId());

        return executor.preview(projectId, request.getDatasetVersionId(), snapshot, samples);
    }

    /**
     * 在当前项目范围读取定义并按需加行锁。
     *
     * @param projectId 项目。
     * @param id 定义。
     * @param lock 是否加锁。
     * @return 数据库实体。
     */
    private PipelineDefinitionEntity required(
            String projectId,
            String id,
            boolean lock) {
        return definitions
                .find(projectId, id, lock)
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "流水线不存在"));
    }

    /**
     * 逐节点校验控制面的插件登记、受限 Schema 和本服务批准的模型引用。
     *
     * @param projectId 项目。
     * @param graph 已校验图。
     * @return 按节点冻结的真实部署契约。
     */
    private Map<String, PluginVO> bindings(String projectId, PipelineWriteRequest graph) {
        var values = new LinkedHashMap<String, PluginVO>();
        for (var node : dag.order(graph)) {
            var plugin =
                    control.pipelineValidate(
                            access.token(),
                            projectId,
                            access.cookie(),
                            access.csrf(),
                            node.getPluginId(),
                            new PipelinePluginValidationRequest(node.getConfig()));
            if (SyntheticKind.includes(plugin.getPluginId())) {
                models.require(
                        projectId,
                        node.getConfig().get("modelRef"),
                        node.getConfig().get("credentialRef"));
            }
            values.put(node.getId(), plugin);
        }

        return values;
    }

    /**
     * 校验冻结模型节点的预算及输入分区。
     *
     * @param snapshot 已校验冻结图。
     * @param request 当前执行预算。
     * @param split 固定输入分区。
     */
    private void requireModelRun(
            PipelineSnapshot snapshot,
            PipelineRunRequest request,
            DataSplit split) {
        if (snapshot.getPlugins().values().stream()
                .noneMatch(value -> SyntheticKind.includes(value.getPluginId()))) {
            return;
        }
        if (split == DataSplit.GOLD) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "GOLD 版本不能作为模型合成和预标注输入");
        }
        if (Objects.requireNonNullElse(request.getTokenBudget(), 0L) < 1) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "模型流水线必须提供 Token 预算");
        }
    }
}
