package com.hub.controlplane.mapper.project;

import com.hub.core.bo.project.QuotaReservation;
import com.hub.core.bo.task.TaskQuotaUsage;
import com.hub.core.enums.Permission;
import com.hub.core.vo.project.QuotaVO;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 配额账本只访问控制面数据库，调用方持有项目行锁后进行写入。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class QuotaMapper {

    /**
     * 只读取已终止任务的真实预算绑定和用量，不能由回调指定其他预占或主体。
     *
     * @param projectId 项目。
     * @param taskId 任务。
     * @return 受控结算来源。
     */
    public Optional<TaskQuotaUsage> completedTask(String projectId, String taskId) {
        return jdbc
                .query(
                        """
                            SELECT quota_reservation_id,created_by,actual_storage_bytes,actual_tokens
                            FROM async_tasks WHERE project_id=? AND task_id=?
                                AND status IN ('SUCCEEDED','FAILED','CANCELLED')
                            \
                            """,
                        (result, index) ->
                                new TaskQuotaUsage(
                                        result.getString("quota_reservation_id"),
                                        result.getString("created_by"),
                                        result.getLong("actual_storage_bytes"),
                                        result.getLong("actual_tokens")),
                        projectId,
                        taskId)
                .stream()
                .findFirst();
    }

    /** 本服务数据源。 */
    private final JdbcTemplate jdbc;

    /**
     * 读取配额、用量与全部未结算预占；旧月未结算任务仍占当前可用容量。
     *
     * @param projectId 项目标识。
     * @param month 当前 UTC 月。
     * @return 实际账本视图。
     */
    public QuotaVO usage(String projectId, String month) {
        return jdbc.queryForObject(
                """
                    SELECT p.storage_limit_bytes,p.storage_used_bytes,p.monthly_token_limit,
                    coalesce((SELECT sum(storage_bytes)
                    FROM quota_reservations
                    WHERE project_id=p.project_id
                    AND NOT settled),0) AS reserved_storage,coalesce((SELECT sum(tokens)
                    FROM quota_reservations
                    WHERE project_id=p.project_id
                    AND NOT settled),0) AS reserved_tokens,coalesce((SELECT tokens_used
                    FROM project_monthly_usage
                    WHERE project_id=p.project_id
                    AND month=?),0) AS used_tokens
                    FROM projects p
                    WHERE project_id=?\
                    """,
                (rs, rowIndex) ->
                        new QuotaVO(
                                rs.getLong("storage_limit_bytes"),
                                rs.getLong("storage_used_bytes"),
                                rs.getLong("reserved_storage"),
                                rs.getLong("monthly_token_limit"),
                                rs.getLong("used_tokens"),
                                rs.getLong("reserved_tokens"),
                                month),
                month,
                projectId);
    }

    /**
     * 更新项目上限。
     *
     * @param projectId 项目标识。
     * @param storage 字节上限。
     * @param tokens 月度 Token 上限。
     */
    public void limits(
            String projectId,
            long storage,
            long tokens) {
        jdbc.update(
                """
                    UPDATE projects
                    SET storage_limit_bytes=?,monthly_token_limit=?,updated_at=now()
                    WHERE project_id=?\
                    """,
                storage,
                tokens,
                projectId);
    }

    /**
     * 查询主体作用域内的幂等申请。
     *
     * @param projectId 项目标识。
     * @param subjectId 主体标识。
     * @param key 请求键。
     * @return 历史申请或空。
     */
    public Optional<QuotaReservation> findByKey(
            String projectId,
            String subjectId,
            String key) {
        return jdbc
                .query(
                        """
                            SELECT *
                            FROM quota_reservations
                            WHERE project_id=?
                            AND subject_id=?
                            AND request_key=?\
                            """,
                        this::row,
                        projectId,
                        subjectId,
                        key)
                .stream()
                .findFirst();
    }

    /**
     * 按项目读取预占，禁止跨项目引用。
     *
     * @param projectId 项目标识。
     * @param reservationId 预占标识。
     * @return 预占或空。
     */
    public Optional<QuotaReservation> find(String projectId, String reservationId) {
        return jdbc
                .query(
                        "SELECT * FROM quota_reservations WHERE project_id=? AND reservation_id=?",
                        this::row,
                        projectId,
                        reservationId)
                .stream()
                .findFirst();
    }

    /**
     * 保存已校验预占。
     *
     * @param value 新预占。
     */
    public void insert(QuotaReservation value) {
        jdbc.update(
                """
                    INSERT INTO quota_reservations(reservation_id,project_id,subject_id,
                    request_key,storage_bytes,tokens,month,permission)
                    VALUES (?,?,?,?,?,?,?,?)\
                    """,
                value.getId(),
                value.getProjectId(),
                value.getSubjectId(),
                value.getRequestKey(),
                value.getStorageBytes(),
                value.getTokens(),
                value.getMonth(),
                value.getPermission().name());
    }

    /**
     * 结算并累计实际用量，未使用预占自动释放；业务事务确保只结算一次。
     *
     * @param value 原预占。
     * @param storage 实际存储。
     * @param tokens 实际 Token。
     * @param month 结算所属 UTC 月，长任务需按执行批次结算。
     */
    public void settle(
            QuotaReservation value,
            long storage,
            long tokens,
            String month) {
        jdbc.update(
                """
                    UPDATE quota_reservations
                    SET settled=true,actual_storage_bytes=?,actual_tokens=?
                    WHERE reservation_id=?
                    AND project_id=?\
                    """,
                storage,
                tokens,
                value.getId(),
                value.getProjectId());
        jdbc.update(
                "UPDATE projects SET storage_used_bytes=storage_used_bytes+? WHERE project_id=?",
                storage,
                value.getProjectId());
        jdbc.update(
                """
                    INSERT INTO project_monthly_usage(project_id,month,tokens_used)
                    VALUES (?,?,?) ON CONFLICT (project_id,month) DO UPDATE
                    SET tokens_used=project_monthly_usage.tokens_used+EXCLUDED.tokens_used\
                    """,
                value.getProjectId(),
                month,
                tokens);
    }

    /**
     * 从数据库恢复资源预占。
     *
     * @param rs 当前行。
     * @param index 行号。
     * @return 内部预占载体。
     * @throws SQLException 数据库读取失败。
     */
    private QuotaReservation row(ResultSet rs, int index) throws SQLException {
        return new QuotaReservation(
                rs.getString("reservation_id"),
                rs.getString("project_id"),
                rs.getString("subject_id"),
                rs.getString("request_key"),
                rs.getLong("storage_bytes"),
                rs.getLong("tokens"),
                rs.getString("month"),
                Permission.valueOf(rs.getString("permission")),
                rs.getBoolean("settled"),
                (Long) rs.getObject("actual_storage_bytes"),
                (Long) rs.getObject("actual_tokens"));
    }
}
