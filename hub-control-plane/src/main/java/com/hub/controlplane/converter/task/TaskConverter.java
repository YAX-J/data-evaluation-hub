package com.hub.controlplane.converter.task;

import com.hub.controlplane.entity.task.TaskEntity;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.core.bo.task.TaskRow;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.vo.task.TaskRunVO;
import java.util.List;
import java.util.Optional;

/** 任务数据库实体与原有可恢复状态载体的转换，不执行状态机和租约判断。 */
public final class TaskConverter {

    /** 无状态转换器不允许实例化。 */
    private TaskConverter() {}

    /**
     * 恢复公开任务视图和内部租约载体，保持原有字段与 JSON 规则。
     *
     * @param entity 持久化实体。
     * @return 公共载体与租约元数据。
     */
    public static TaskRow row(TaskEntity entity) {
        var view =
                TaskRunVO.builder()
                        .id(entity.getId())
                        .name(entity.getName())
                        .type(TaskType.valueOf(entity.getType()))
                        .status(TaskStatus.valueOf(entity.getStatus()))
                        .priority(entity.getPriority())
                        .progress(entity.getProgress())
                        .checkpoint(TaskRules.map(entity.getCheckpoint()))
                        .storageBytes(entity.getActualStorageBytes())
                        .tokens(entity.getActualTokens())
                        .cost(entity.getCost())
                        .cancelRequested(entity.isCancelRequested())
                        .error(entity.getError())
                        .outputVersionId(entity.getOutputVersionId())
                        .createdAt(entity.getCreatedAt())
                        .updatedAt(entity.getUpdatedAt())
                        .build();
        return new TaskRow(
                view,
                entity.getProjectId(),
                entity.getCreatedBy(),
                entity.getIdempotencyKey(),
                entity.getRequestHash(),
                entity.getQuotaReservationId(),
                TaskRules.map(entity.getPayload()),
                entity.getWorkerId(),
                entity.getLeaseHash(),
                entity.getLeaseUntil(),
                entity.getAttempt());
    }

    /**
     * 保留任务不存在的查询语义。
     *
     * @param entity 查询结果。
     * @return 内部任务或空。
     */
    public static Optional<TaskRow> row(Optional<TaskEntity> entity) {
        return entity.map(TaskConverter::row);
    }

    /**
     * 转换受控源对象清理列表。
     *
     * @param entities 有界任务列表。
     * @return 内部清理列表。
     */
    public static List<TaskRow> rows(List<TaskEntity> entities) {
        return entities.stream().map(TaskConverter::row).toList();
    }

    /**
     * 转换公开任务分页，不返回租约摘要或内部输入。
     *
     * @param entities 当前页数据库任务。
     * @return 公开视图页。
     */
    public static List<TaskRunVO> views(List<TaskEntity> entities) {
        return entities.stream().map(TaskConverter::row).map(TaskRow::getView).toList();
    }

    /**
     * 在服务完成规则校验后准备 JSONB 和数据库状态值。
     *
     * @param value 内部任务载体。
     * @return 本服务数据库实体。
     */
    public static TaskEntity entity(TaskRow value) {
        var view = value.getView();
        return TaskEntity.builder()
                .id(view.getId())
                .projectId(value.getProjectId())
                .createdBy(value.getCreatedBy())
                .name(view.getName())
                .type(view.getType().name())
                .status(view.getStatus().name())
                .priority(view.getPriority())
                .idempotencyKey(value.getIdempotencyKey())
                .requestHash(value.getRequestHash())
                .payload(TaskRules.json(value.getPayload()))
                .checkpoint(TaskRules.json(view.getCheckpoint()))
                .quotaReservationId(value.getQuotaReservationId())
                .progress(view.getProgress())
                .actualStorageBytes(view.getStorageBytes())
                .actualTokens(view.getTokens())
                .cost(view.getCost())
                .cancelRequested(view.isCancelRequested())
                .workerId(value.getWorkerId())
                .leaseHash(value.getLeaseHash())
                .leaseUntil(value.getLeaseUntil())
                .attempt(value.getAttempt())
                .error(view.getError())
                .outputVersionId(view.getOutputVersionId())
                .createdAt(view.getCreatedAt())
                .updatedAt(view.getUpdatedAt())
                .build();
    }
}
