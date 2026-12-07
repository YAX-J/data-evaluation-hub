package com.hub.pipeline.service.pipeline;

import com.hub.core.bo.pipeline.PipelineCheckpoint;
import com.hub.core.bo.pipeline.PipelineSnapshot;
import com.hub.core.dto.pipeline.PipelineRunRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.TaskStatus;
import com.hub.core.exception.HubException;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.pipeline.entity.pipeline.PipelineOperatorStateEntity;
import com.hub.pipeline.entity.pipeline.PipelineRunEntity;
import com.hub.pipeline.entity.pipeline.PipelineSampleMarkerEntity;
import com.hub.pipeline.entity.pipeline.PipelineShardEntity;
import com.hub.pipeline.mapper.pipeline.PipelineDefinitionMapper;
import com.hub.pipeline.mapper.pipeline.PipelineRunMapper;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 仅拥有加工数据库的运行短事务，禁止把远程控制面调用放入跨服务数据库事务。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class PipelineRunTransactions {

    /** 当前定义用于提交时核对修订。 */
    private final PipelineDefinitionMapper definitions;

    /** 当前服务运行与分片目录。 */
    private final PipelineRunMapper runs;

    /** 固定快照与检查点编码。 */
    private final PipelineJson json;

    /**
     * 先持久化运行意图，再允许外层调用远程预算任务，响应丢失可按原键重放。
     *
     * @param projectId 项目。
     * @param pipelineId 定义标识。
     * @param subjectId 真实创建主体。
     * @param key 本主体幂等键。
     * @param hash 用户输入摘要。
     * @param snapshot 固定图及部署绑定。
     * @param request 已规范化的输入与预算。
     * @param split 唯一输入分区。
     * @return 已持久化的原始或新运行。
     */
    @Transactional
    public PipelineRunEntity prepare(
            String projectId,
            String pipelineId,
            String subjectId,
            String key,
            String hash,
            PipelineSnapshot snapshot,
            PipelineRunRequest request,
            DataSplit split) {
        var definition =
                definitions
                        .find(projectId, pipelineId, true)
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "流水线不存在"));
        var prior = runs.byKey(projectId, pipelineId, subjectId, key);

        if (prior.isPresent()) {
            if (!prior.get().getRequestHash().equals(hash)) {
                throw new HubException(ErrorCode.CONFLICT, "同一提交键的运行输入不一致");
            }
            return prior.get();
        }
        if (definition.getRevision() != snapshot.getDefinition().getExpectedRevision()) {
            throw new HubException(ErrorCode.CONFLICT, "流水线已被修改，请重新提交");
        }

        var entity =
                PipelineRunEntity.builder()
                        .id(UUID.randomUUID().toString())
                        .projectId(projectId)
                        .pipelineId(pipelineId)
                        .requestedBy(subjectId)
                        .idempotencyKey(key)
                        .requestHash(hash)
                        .definitionSnapshot(json.encode(snapshot))
                        .inputVersionIds(
                                json.encode(java.util.List.of(request.getDatasetVersionId())))
                        .split(split.name())
                        .requestPayload(json.encode(request))
                        .build();
        runs.insert(projectId, entity);

        return required(projectId, entity.getId());
    }

    /**
     * 将远程真实任务单向绑定到本运行，不允许后续替换。
     *
     * @param projectId 项目。
     * @param id 运行。
     * @param taskId 真实控制面任务。
     * @return 最新运行。
     */
    @Transactional
    public PipelineRunEntity bind(
            String projectId,
            String id,
            String taskId) {
        if (runs.bind(projectId, id, taskId) != 1) {
            throw new HubException(ErrorCode.CONFLICT, "流水线任务绑定不一致");
        }
        return required(projectId, id);
    }

    /**
     * 确认本实例使用最新代次，后续所有写入均带代次条件。
     *
     * @param projectId 项目。
     * @param id 运行。
     * @param attempt 当前全局租约代次。
     * @return 带有已提交节点检查点的运行。
     */
    @Transactional
    public PipelineRunEntity claim(
            String projectId,
            String id,
            int attempt) {
        if (runs.claim(projectId, id, attempt) != 1) {
            throw new HubException(ErrorCode.CONFLICT, "旧领取者不能改写流水线运行");
        }
        return required(projectId, id);
    }

    /**
     * 在同一短事务内写入真实分片目录与输入断点，避免恢复时重复执行已提交批次。
     *
     * @param entity 当前代次运行。
     * @param checkpoint 当前已完成批次的检查点。
     * @param shard 实际上传的节点分片，无输出时为空。
     * @param nodeId 当前节点。
     * @param inputs 本批次新增的输入身份。
     * @param outputs 本批次新增的输出身份。
     */
    @Transactional
    public void checkpoint(
            PipelineRunEntity entity,
            PipelineCheckpoint checkpoint,
            PipelineShardEntity shard,
            String nodeId,
            List<PipelineSampleMarkerEntity> inputs,
            List<PipelineSampleMarkerEntity> outputs) {
        checkpoint(entity, checkpoint, shard, nodeId, inputs, outputs, List.of());
    }

    /**
     * 同时提交算子状态、分片目录和样本偏移，回滚时三者均不可见。
     *
     * @param entity 当前代次运行。
     * @param checkpoint 已完成批次的检查点。
     * @param shard 当前批次分片，可为空。
     * @param nodeId 当前节点。
     * @param inputs 新输入身份。
     * @param outputs 新输出身份。
     * @param operatorState 算子状态变更。
     */
    @Transactional
    public void checkpoint(
            PipelineRunEntity entity,
            PipelineCheckpoint checkpoint,
            PipelineShardEntity shard,
            String nodeId,
            List<PipelineSampleMarkerEntity> inputs,
            List<PipelineSampleMarkerEntity> outputs,
            List<PipelineOperatorStateEntity> operatorState) {
        var current = runs.find(entity.getProjectId(), entity.getId(), true).orElseThrow();

        if (current.getOwnerAttempt() != entity.getOwnerAttempt()
                || !"RUNNING".equals(current.getStatus())) {
            throw new HubException(ErrorCode.CONFLICT, "流水线领取已经失效");
        }
        if (shard != null) {
            runs.insertShard(entity.getProjectId(), shard);
        }
        if (!inputs.isEmpty()) {
            runs.remember(entity.getProjectId(), entity.getId(), nodeId, "INPUT", inputs);
        }
        if (!outputs.isEmpty()) {
            runs.remember(entity.getProjectId(), entity.getId(), nodeId, "OUTPUT", outputs);
        }
        if (!operatorState.isEmpty()) {
            runs.rememberOperatorState(
                    entity.getProjectId(), entity.getId(), nodeId, operatorState);
        }
        entity.setCheckpoint(json.encode(checkpoint));

        if (runs.save(entity.getProjectId(), entity) != 1) {
            throw new HubException(ErrorCode.CONFLICT, "流水线断点提交失败");
        }
    }

    /**
     * 保存真实终态或进度，不修改冻结定义和固定输入。
     *
     * @param entity 具有当前代次的运行实体。
     */
    @Transactional
    public void save(PipelineRunEntity entity) {
        if (runs.save(entity.getProjectId(), entity) != 1) {
            throw new HubException(ErrorCode.CONFLICT, "流水线状态已变化");
        }
    }

    /**
     * 从控制面真实终态核对本地结果，补偿取消、权限撤回或完成响应丢失。
     *
     * @param projectId 项目。
     * @param id 固定运行。
     * @param task 已由控制面按绑定验证的真实任务。
     */
    @Transactional
    public void reconcile(
            String projectId,
            String id,
            TaskRunVO task) {
        if (!Set.of(TaskStatus.SUCCEEDED, TaskStatus.FAILED, TaskStatus.CANCELLED)
                .contains(task.getStatus())) {
            return;
        }

        var row = runs.find(projectId, id, true).orElseThrow();

        if (!task.getId().equals(row.getTaskId())
                || !Set.of("QUEUED", "RUNNING").contains(row.getStatus())) {
            return;
        }
        if (task.getStatus() == TaskStatus.SUCCEEDED && !id.equals(task.getOutputVersionId())) {
            throw new HubException(ErrorCode.CONFLICT, "流水线终态产物绑定不一致");
        }
        row.setStatus(task.getStatus().name());
        row.setProgress(task.getProgress());
        row.setOutputVersionId(task.getOutputVersionId());
        row.setErrorCode(task.getError());

        if (runs.save(projectId, row) != 1) {
            throw new HubException(ErrorCode.CONFLICT, "终态已被其他实例同步");
        }
    }

    /**
     * 在同项目内恢复完整运行实体。
     *
     * @param projectId 项目。
     * @param id 运行。
     * @return 持久化运行。
     */
    private PipelineRunEntity required(String projectId, String id) {
        return runs.find(projectId, id, false)
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "流水线运行不存在"));
    }
}
