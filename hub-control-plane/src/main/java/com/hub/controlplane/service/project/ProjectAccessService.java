package com.hub.controlplane.service.project;

import com.hub.controlplane.converter.project.ProjectConverter;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.core.bo.project.ProjectRow;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.ProjectRole;
import com.hub.core.exception.HubException;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/** 服务层统一项目归属与 RBAC 检查，组织管理员也不能绕过成员关系。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class ProjectAccessService {

    /** 项目及成员数据源。 */
    private final ProjectMapper projects;

    /** 当前真实主体。 */
    private final AccountService accounts;

    /**
     * 在服务入口验证当前主体的项目权限。
     *
     * @param projectId 项目标识。
     * @param permission 所需权限。
     * @return 绑定当前角色的活动项目。
     */
    public ProjectRow require(String projectId, Permission permission) {
        return require(projectId, permission, false);
    }

    /**
     * 锁定项目后校验权限，调用方必须在事务内执行。
     *
     * @param projectId 项目标识。
     * @param permission 所需权限。
     * @param lock 是否锁定项目。
     * @return 绑定当前角色的项目。
     */
    public ProjectRow require(
            String projectId,
            Permission permission,
            boolean lock) {
        var subjectId = accounts.current().getId();
        if (!lock) {
            var project = ProjectConverter.row(projects.findMemberProject(projectId, subjectId));
            return authorize(permission, project, project.map(ProjectRow::getRole));
        }
        // 写请求等待项目锁后另起语句，确保能看到等待期间已提交的成员变更。
        var project = ProjectConverter.row(projects.find(projectId, true));
        return authorize(permission, project, projects.role(projectId, subjectId));
    }

    /**
     * 先取得预占锁，再校验最新成员角色。调用方须在同一事务的后续语句中读取预算快照。
     *
     * @param projectId 项目标识。
     * @param permission 申请所需权限。
     * @return 已授权的申请人标识。
     */
    public String requireReservation(String projectId, Permission permission) {
        var subjectId = accounts.current().getId();
        var project = ProjectConverter.row(projects.lockForReservation(projectId));
        authorize(permission, project, projects.role(projectId, subjectId));
        return subjectId;
    }

    /**
     * 在同步结算事务中校验项目权限。只要累计存储就需要更新项目，须直接取得排他锁。
     *
     * @param projectId 项目标识。
     * @param storageBytes 本次实际增加的存储字节。
     * @return 已授权的结算人标识，调用方还须核对预占归属。
     */
    public String requireSettlement(String projectId, long storageBytes) {
        var subjectId = accounts.current().getId();
        var project = storageBytes == 0
                ? projects.lockForTokenSettlement(projectId)
                : projects.find(projectId, true);
        authorize(Permission.PROJECT_READ, ProjectConverter.row(project), projects.role(projectId, subjectId));
        return subjectId;
    }

    /**
     * 统一校验各类项目锁下的成员关系、归档状态与角色权限。
     *
     * @param permission 所需权限。
     * @param project 当前事务读取的项目。
     * @param membership 本次读取的真实主体角色。
     * @return 带成员角色的活动项目。
     */
    private ProjectRow authorize(
            Permission permission,
            Optional<ProjectRow> project,
            Optional<ProjectRole> membership) {
        // 先校验成员关系，私有项目越权始终为 403，不泄露其资产或配额。
        var role = membership.orElseThrow(() -> new HubException(ErrorCode.FORBIDDEN, "没有访问该项目的权限"));

        if (project.isEmpty() || project.get().isArchived()) {
            throw new HubException(ErrorCode.NOT_FOUND, "项目不存在或已归档");
        }
        if (permission == null || !permissions(role).contains(permission)) {
            throw new HubException(ErrorCode.FORBIDDEN, "没有执行该项目操作的权限");
        }
        project.get().setRole(role);

        return project.get();
    }

    /**
     * 返回受控项目角色的权限矩阵，组织级权限不通过项目角色授予。
     *
     * @param role 数据库中保存的角色。
     * @return 不可修改权限列表。
     */
    public List<Permission> permissions(ProjectRole role) {
        if (role == null) {
            throw new HubException(ErrorCode.FORBIDDEN, "项目角色无效");
        }
        return switch (role) {
            case PROJECT_ADMIN ->
                    List.of(
                            Permission.PROJECT_READ,
                            Permission.PROJECT_MANAGE,
                            Permission.DATASET_WRITE,
                            Permission.PIPELINE_WRITE,
                            Permission.EVAL_WRITE,
                            Permission.ARENA_REVIEW,
                            Permission.GATE_WRITE,
                            Permission.SUT_WRITE,
                            Permission.PLUGIN_MANAGE,
                            Permission.CREDENTIAL_MANAGE,
                            Permission.CREDENTIAL_USE);
            case DEVELOPER ->
                    List.of(
                            Permission.PROJECT_READ,
                            Permission.DATASET_WRITE,
                            Permission.PIPELINE_WRITE,
                            Permission.EVAL_WRITE,
                            Permission.SUT_WRITE,
                            Permission.CREDENTIAL_USE);
            case EVALUATOR ->
                    List.of(
                            Permission.PROJECT_READ,
                            Permission.EVAL_WRITE,
                            Permission.ARENA_REVIEW,
                            Permission.CREDENTIAL_USE);
            case VIEWER -> List.of(Permission.PROJECT_READ);
        };
    }
}
