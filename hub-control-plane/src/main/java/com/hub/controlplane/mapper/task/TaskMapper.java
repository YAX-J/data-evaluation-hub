package com.hub.controlplane.mapper.task;

import com.hub.controlplane.service.task.TaskRules;
import com.hub.core.bo.task.TaskRow;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.vo.task.TaskRunVO;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只访问控制面任务表；项目锁先于任务锁，避免与配额结算死锁。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class TaskMapper {

    /** 控制面数据源。 */
    private final JdbcTemplate jdbc;

    /**
     * 获取尚未确认源文件清理的终态导入任务。
     *
     * @return 有界清理列表。
     */
    public List<TaskRow> pendingSourceCleanup() {
        return jdbc.query(
                """
                    SELECT t.* FROM async_tasks t LEFT JOIN dataset_source_cleanup c
                        ON c.project_id=t.project_id AND c.task_id=t.task_id
                    WHERE t.type='DATASET_IMPORT' AND t.status IN ('SUCCEEDED','FAILED','CANCELLED')
                        AND c.task_id IS NULL ORDER BY t.updated_at,t.task_id LIMIT 10
                    \
                    """,
                this::row);
    }

    /**
     * 精确源对象版本删除成功后记录清理结果，失败时下次继续。
     *
     * @param project 项目。
     * @param id 任务。
     */
    public void sourceCleaned(String project, String id) {
        jdbc.update(
                """
                    INSERT INTO dataset_source_cleanup(project_id,task_id)
                    VALUES (?,?) ON CONFLICT DO NOTHING\
                    """,
                project,
                id);
    }

    /**
     * 核对当前任务预占的实际用量上界。
     *
     * @param reservation 预占标识。
     * @param storage 实际存储。
     * @param tokens 实际 Token。
     * @return 没有突破预占时为真。
     */
    public boolean withinBudget(
            String reservation,
            long storage,
            long tokens) {
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        """
                            SELECT EXISTS(SELECT FROM quota_reservations WHERE reservation_id=?
                                AND storage_bytes>=? AND tokens>=? AND NOT settled)
                            \
                            """,
                        Boolean.class,
                        reservation,
                        storage,
                        tokens));
    }

    /**
     * 按项目和任务读取受控行。
     *
     * @param project 项目标识。
     * @param id 任务标识。
     * @param lock 是否锁定。
     * @return 已存在任务。
     */
    public Optional<TaskRow> find(
            String project,
            String id,
            boolean lock) {
        return jdbc
                .query(
                        "SELECT * FROM async_tasks WHERE project_id=? AND task_id=?"
                                + (lock ? " FOR UPDATE" : ""),
                        this::row,
                        project,
                        id)
                .stream()
                .findFirst();
    }

    /**
     * 读取相同主体的提交键。
     *
     * @param project 项目。
     * @param subject 提交者。
     * @param key 幂等键。
     * @return 已有任务。
     */
    public Optional<TaskRow> byKey(
            String project,
            String subject,
            String key) {
        return jdbc
                .query(
                        """
                            SELECT *
                            FROM async_tasks
                            WHERE project_id=?
                            AND created_by=?
                            AND idempotency_key=?\
                            """,
                        this::row,
                        project,
                        subject,
                        key)
                .stream()
                .findFirst();
    }

    /**
     * 插入已完成授权和配额预占的任务。
     *
     * @param value 任务行。
     */
    public void insert(TaskRow value) {
        var view = value.getView();
        jdbc.update(
                """
                    INSERT INTO async_tasks(task_id,project_id,created_by,name,type,priority,status,
                        idempotency_key,request_hash,payload,quota_reservation_id)
                    VALUES (?,?,?,?,?,?,'QUEUED',?,?,?::jsonb,?)
                    \
                    """,
                view.getId(),
                value.getProjectId(),
                value.getCreatedBy(),
                view.getName(),
                view.getType().name(),
                view.getPriority(),
                value.getIdempotencyKey(),
                value.getRequestHash(),
                TaskRules.json(value.getPayload()),
                value.getQuotaReservationId());
    }

    /**
     * 按优先级领取候选，先锁项目并跳过其他调度者已占用的项目。
     *
     * @param types 当前 Worker 实现的类型。
     * @return 候选任务。
     */
    public Optional<TaskRow> candidate(List<TaskType> types) {
        var placeholders = String.join(",", Collections.nCopies(types.size(), "?"));
        return jdbc
                .query(
                        """
                            SELECT t.* FROM async_tasks t JOIN projects p ON p.project_id=t.project_id
                            WHERE t.type IN (%s) AND (t.status IN ('QUEUED','PENDING')
                                OR (t.status='RUNNING' AND t.lease_until < now()))
                            ORDER BY t.priority DESC,t.created_at,t.task_id
                            LIMIT 1 FOR UPDATE OF p SKIP LOCKED
                            \
                            """
                                .formatted(placeholders),
                        this::row,
                        types.stream().map(Enum::name).toArray())
                .stream()
                .findFirst();
    }

    /**
     * 保存当前行，执行前必须持有项目和任务锁。
     *
     * @param value 更新后的任务。
     */
    public void save(TaskRow value) {
        var view = value.getView();
        jdbc.update(
                """
                    UPDATE async_tasks SET status=?,progress=?,checkpoint=?::jsonb,
                        actual_storage_bytes=?,actual_tokens=?,cost=?,cancel_requested=?,worker_id=?,lease_hash=?,
                        lease_until=?,attempt=?,error=?,output_version_id=?,updated_at=now()
                    WHERE project_id=? AND task_id=?
                    \
                    """,
                view.getStatus().name(),
                view.getProgress(),
                TaskRules.json(view.getCheckpoint()),
                view.getStorageBytes(),
                view.getTokens(),
                view.getCost(),
                view.isCancelRequested(),
                value.getWorkerId(),
                value.getLeaseHash(),
                value.getLeaseUntil(),
                value.getAttempt(),
                view.getError(),
                view.getOutputVersionId(),
                value.getProjectId(),
                view.getId());
    }

    /**
     * 保存无秘密的状态事件。
     *
     * @param value 当前任务。
     */
    public void event(TaskRow value) {
        jdbc.update(
                """
                    INSERT INTO task_events(event_id,project_id,task_id,status,attempt)
                    VALUES (?,?,?,?,?)\
                    """,
                UUID.randomUUID().toString(),
                value.getProjectId(),
                value.getView().getId(),
                value.getView().getStatus().name(),
                value.getAttempt());
    }

    /**
     * 项目任务稳定分页。
     *
     * @param project 项目。
     * @param limit 页大小。
     * @param offset 偏移。
     * @return 当前页。
     */
    public List<TaskRunVO> list(
            String project,
            int limit,
            long offset) {
        return jdbc
                .query(
                        """
                            SELECT *
                            FROM async_tasks
                            WHERE project_id=?
                            ORDER BY created_at DESC,task_id
                            LIMIT ?
                            OFFSET ?\
                            """,
                        this::row,
                        project,
                        limit,
                        offset)
                .stream()
                .map(TaskRow::getView)
                .toList();
    }

    /**
     * 统计项目任务。
     *
     * @param project 项目。
     * @return 总数。
     */
    public long count(String project) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM async_tasks WHERE project_id=?", Long.class, project);
    }

    /**
     * 恢复单条持久化任务。
     *
     * @param result 数据行。
     * @param index 行索引。
     * @return 内部任务载体。
     * @throws SQLException 数据读取失败。
     */
    private TaskRow row(ResultSet result, int index) throws SQLException {
        var view =
                TaskRunVO.builder()
                        .id(result.getString("task_id"))
                        .name(result.getString("name"))
                        .type(TaskType.valueOf(result.getString("type")))
                        .status(TaskStatus.valueOf(result.getString("status")))
                        .priority(result.getInt("priority"))
                        .progress(result.getInt("progress"))
                        .checkpoint(TaskRules.map(result.getString("checkpoint")))
                        .storageBytes(result.getLong("actual_storage_bytes"))
                        .tokens(result.getLong("actual_tokens"))
                        .cost(result.getBigDecimal("cost"))
                        .cancelRequested(result.getBoolean("cancel_requested"))
                        .error(result.getString("error"))
                        .outputVersionId(result.getString("output_version_id"))
                        .createdAt(result.getObject("created_at", OffsetDateTime.class))
                        .updatedAt(result.getObject("updated_at", OffsetDateTime.class))
                        .build();
        return new TaskRow(
                view,
                result.getString("project_id"),
                result.getString("created_by"),
                result.getString("idempotency_key"),
                result.getString("request_hash"),
                result.getString("quota_reservation_id"),
                TaskRules.map(result.getString("payload")),
                result.getString("worker_id"),
                result.getString("lease_hash"),
                result.getObject("lease_until", OffsetDateTime.class),
                result.getInt("attempt"));
    }
}
