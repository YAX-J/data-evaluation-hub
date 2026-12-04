package com.hub.controlplane.mapper.project;

import com.hub.core.bo.project.ProjectRow;
import com.hub.core.enums.ProjectRole;
import com.hub.core.vo.project.AuditEventVO;
import com.hub.core.vo.project.MemberVO;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 项目、成员及只追加审计的数据访问，所有查询显式限定项目或主体。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class ProjectMapper {

    /** 本服务拥有的数据库。 */
    private final JdbcTemplate jdbc;

    /**
     * 读取并锁定项目，以串行化成员及配额修改。
     *
     * @param projectId 项目标识。
     * @param lock 是否加事务行锁。
     * @return 项目或空。
     */
    public Optional<ProjectRow> find(String projectId, boolean lock) {
        return jdbc
                .query(
                        "SELECT * FROM projects WHERE project_id=?" + (lock ? " FOR UPDATE" : ""),
                        this::row,
                        projectId)
                .stream()
                .findFirst();
    }

    /**
     * 查询主体的项目角色，不接受外部角色头。
     *
     * @param projectId 项目标识。
     * @param subjectId 已认证主体。
     * @return 项目角色或空。
     */
    public Optional<ProjectRole> role(String projectId, String subjectId) {
        return jdbc
                .query(
                        "SELECT role FROM project_members WHERE project_id=? AND subject_id=?",
                        (rs, rowIndex) -> ProjectRole.valueOf(rs.getString(1)),
                        projectId,
                        subjectId)
                .stream()
                .findFirst();
    }

    /**
     * 分页读取主体被授权的活动项目。
     *
     * @param subjectId 主体标识。
     * @param query 名称的字面量子串。
     * @param limit 页大小。
     * @param offset 起始偏移。
     * @return 稳定排序的项目。
     */
    public List<ProjectRow> list(
            String subjectId,
            String query,
            int limit,
            long offset) {
        return jdbc.query(
                """
                    SELECT p.*,m.role
                    FROM projects p
                    JOIN project_members m ON m.project_id=p.project_id
                    WHERE m.subject_id=?
                    AND NOT p.archived
                    AND strpos(lower(p.name),lower(?))>0
                    ORDER BY p.created_at DESC,p.project_id
                    LIMIT ?
                    OFFSET ?\
                    """,
                (rs, rowIndex) -> {
                    var project = row(rs, rowIndex);
                    project.setRole(ProjectRole.valueOf(rs.getString("role")));

                    return project;
                },
                subjectId,
                query,
                limit,
                offset);
    }

    /**
     * 统计当前主体可见项目数。
     *
     * @param subjectId 主体标识。
     * @param query 名称字面量子串。
     * @return 项目数。
     */
    public long count(String subjectId, String query) {
        return jdbc.queryForObject(
                """
                    SELECT count(*)
                    FROM projects p
                    JOIN project_members m ON m.project_id=p.project_id
                    WHERE m.subject_id=?
                    AND NOT p.archived
                    AND strpos(lower(p.name),lower(?))>0\
                    """,
                Long.class,
                subjectId,
                query);
    }

    /**
     * 创建项目。
     *
     * @param id 新项目标识。
     * @param name 名称。
     * @param description 说明。
     */
    public void insert(
            String id,
            String name,
            String description) {
        jdbc.update(
                "INSERT INTO projects(project_id,name,description) VALUES (?,?,?)",
                id,
                name,
                description);
    }

    /**
     * 更新项目可变元数据。
     *
     * @param id 项目标识。
     * @param name 名称。
     * @param description 说明。
     */
    public void update(
            String id,
            String name,
            String description) {
        jdbc.update(
                "UPDATE projects SET name=?,description=?,updated_at=now() WHERE project_id=?",
                name,
                description,
                id);
    }

    /**
     * 归档项目，保留资产、成员和审计。
     *
     * @param id 项目标识。
     */
    public void archive(String id) {
        jdbc.update("UPDATE projects SET archived=true,updated_at=now() WHERE project_id=?", id);
    }

    /**
     * 判断是否存在未结算任务，归档前必须完成或释放资源。
     *
     * @param projectId 项目标识。
     * @return 是否仍有活动预占。
     */
    public boolean hasReservations(String projectId) {
        return jdbc.queryForObject(
                        "SELECT count(*) FROM quota_reservations WHERE project_id=? AND NOT"
                            + " settled",
                        Long.class,
                        projectId)
                > 0;
    }

    /**
     * 成员移除前检查其未结算任务，避免失去成员关系后无法释放预占。
     *
     * @param projectId 项目标识。
     * @param subjectId 成员标识。
     * @return 是否有尚未结算的任务。
     */
    public boolean hasReservations(String projectId, String subjectId) {
        return jdbc.queryForObject(
                        """
                            SELECT count(*)
                            FROM quota_reservations
                            WHERE project_id=?
                            AND subject_id=?
                            AND NOT settled\
                            """,
                        Long.class,
                        projectId,
                        subjectId)
                > 0;
    }

    /**
     * 添加成员，数据库主键拒绝重复绑定。
     *
     * @param projectId 项目标识。
     * @param subjectId 账号标识。
     * @param role 项目角色。
     */
    public void addMember(
            String projectId,
            String subjectId,
            ProjectRole role) {
        jdbc.update(
                "INSERT INTO project_members(project_id,subject_id,role) VALUES (?,?,?)",
                projectId,
                subjectId,
                role.name());
    }

    /**
     * 更新指定成员角色。
     *
     * @param projectId 项目标识。
     * @param subjectId 账号标识。
     * @param role 项目角色。
     */
    public void changeRole(
            String projectId,
            String subjectId,
            ProjectRole role) {
        jdbc.update(
                "UPDATE project_members SET role=? WHERE project_id=? AND subject_id=?",
                role.name(),
                projectId,
                subjectId);
    }

    /**
     * 删除成员绑定。
     *
     * @param projectId 项目标识。
     * @param subjectId 成员标识。
     */
    public void removeMember(String projectId, String subjectId) {
        jdbc.update(
                "DELETE FROM project_members WHERE project_id=? AND subject_id=?",
                projectId,
                subjectId);
    }

    /**
     * 统计仍启用账号中的项目管理员，防止留下无法管理的项目。
     *
     * @param projectId 项目标识。
     * @return 有效管理员数。
     */
    public long adminCount(String projectId) {
        return jdbc.queryForObject(
                """
                    SELECT count(*)
                    FROM project_members m
                    JOIN user_accounts u ON u.subject_id=m.subject_id
                    WHERE m.project_id=?
                    AND m.role='PROJECT_ADMIN'
                    AND u.enabled\
                    """,
                Long.class,
                projectId);
    }

    /**
     * 稳定分页列出真实成员。
     *
     * @param projectId 项目标识。
     * @param limit 页大小。
     * @param offset 偏移。
     * @return 成员视图。
     */
    public List<MemberVO> members(
            String projectId,
            int limit,
            long offset) {
        return jdbc.query(
                """
                    SELECT u.subject_id,u.display_name,u.email,m.role
                    FROM project_members m
                    JOIN user_accounts u ON u.subject_id=m.subject_id
                    WHERE m.project_id=?
                    ORDER BY m.created_at DESC,m.subject_id
                    LIMIT ?
                    OFFSET ?\
                    """,
                (rs, rowIndex) ->
                        new MemberVO(
                                rs.getString(1),
                                rs.getString(2),
                                rs.getString(3),
                                ProjectRole.valueOf(rs.getString(4))),
                projectId,
                limit,
                offset);
    }

    /**
     * 统计可展示成员数。
     *
     * @param projectId 项目标识。
     * @return 成员数。
     */
    public long memberCount(String projectId) {
        return jdbc.queryForObject(
                """
                    SELECT count(*)
                    FROM project_members m
                    JOIN user_accounts u ON u.subject_id=m.subject_id
                    WHERE m.project_id=?\
                    """,
                Long.class,
                projectId);
    }

    /**
     * 在当前业务事务内追加审计，失败则整个操作回滚。
     *
     * @param projectId 项目标识。
     * @param subjectId 当前主体。
     * @param action 受控操作名称。
     * @param resourceId 目标标识。
     */
    public void audit(
            String projectId,
            String subjectId,
            String action,
            String resourceId) {
        jdbc.update(
                """
                    INSERT INTO project_audit_events(event_id,project_id,subject_id,action,
                    resource_id)
                    VALUES (?,?,?,?,?)\
                    """,
                UUID.randomUUID().toString(),
                projectId,
                subjectId,
                action,
                resourceId);
    }

    /**
     * 分页读取指定项目的审计记录。
     *
     * @param projectId 项目标识。
     * @param limit 页大小。
     * @param offset 偏移。
     * @return 不包含敏感正文的审计列表。
     */
    public List<AuditEventVO> audits(
            String projectId,
            int limit,
            long offset) {
        return jdbc.query(
                """
                    SELECT *
                    FROM project_audit_events
                    WHERE project_id=?
                    ORDER BY created_at DESC,event_id
                    LIMIT ?
                    OFFSET ?\
                    """,
                (rs, rowIndex) ->
                        new AuditEventVO(
                                rs.getString("event_id"),
                                rs.getString("project_id"),
                                rs.getString("subject_id"),
                                rs.getString("action"),
                                rs.getString("resource_id"),
                                rs.getObject("created_at", OffsetDateTime.class)),
                projectId,
                limit,
                offset);
    }

    /**
     * 统计项目审计数。
     *
     * @param projectId 项目标识。
     * @return 审计数。
     */
    public long auditCount(String projectId) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM project_audit_events WHERE project_id=?",
                Long.class,
                projectId);
    }

    /**
     * 恢复项目内部载体。
     *
     * @param rs 当前行。
     * @param index 行号。
     * @return 项目内部载体。
     * @throws SQLException 读取失败。
     */
    private ProjectRow row(ResultSet rs, int index) throws SQLException {
        return new ProjectRow(
                rs.getString("project_id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getObject("created_at", OffsetDateTime.class),
                null,
                rs.getBoolean("archived"));
    }
}
