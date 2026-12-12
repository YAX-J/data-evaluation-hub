package com.hub.controlplane.service.impl.project;

import com.hub.controlplane.converter.auth.UserAccountConverter;
import com.hub.controlplane.converter.project.ProjectConverter;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.project.ProjectService;
import com.hub.core.bo.project.ProjectRow;
import com.hub.core.dto.project.MemberRoleRequest;
import com.hub.core.dto.project.MemberWriteRequest;
import com.hub.core.dto.project.ProjectWriteRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.ProjectRole;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.project.AuditEventVO;
import com.hub.core.vo.project.MemberVO;
import com.hub.core.vo.project.ProjectVO;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 项目及成员事务，权限检查、最后管理员保护与审计在同一事务中完成。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class ProjectServiceImpl implements ProjectService {

    /** 项目数据访问。 */
    private final ProjectMapper projects;

    /** 当前主体及组织权限。 */
    private final AccountService accounts;

    /** 真实组织账号查询。 */
    private final UserAccountMapper users;

    /** 项目 RBAC。 */
    private final ProjectAccessService access;

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<ProjectVO> list(
            int page,
            int pageSize,
            String query) {
        var id = accounts.current().getId();
        var items =
                ProjectConverter.rows(
                                projects.list(id, query, pageSize, (long) (page - 1) * pageSize))
                        .stream()
                        .map(this::view)
                        .toList();

        return new PageVO<>(items, projects.count(id, query), page, pageSize);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public ProjectVO create(ProjectWriteRequest request) {
        var subject = accounts.current();

        if (!subject.isProjectCreator()) {
            throw new HubException(ErrorCode.FORBIDDEN, "没有创建项目的权限");
        }

        String id = UUID.randomUUID().toString();
        projects.insert(id, request.getName().trim(), request.getDescription());
        projects.addMember(id, subject.getId(), ProjectRole.PROJECT_ADMIN);
        projects.audit(id, UUID.randomUUID().toString(), subject.getId(), "PROJECT_CREATED", id);

        return get(id);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public ProjectVO get(String projectId) {
        return view(access.require(projectId, Permission.PROJECT_READ));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public ProjectVO update(String projectId, ProjectWriteRequest request) {
        access.require(projectId, Permission.PROJECT_MANAGE, true);
        projects.update(projectId, request.getName().trim(), request.getDescription());
        projects.audit(
                projectId,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "PROJECT_UPDATED",
                projectId);

        return get(projectId);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public void archive(String projectId) {
        access.require(projectId, Permission.PROJECT_MANAGE, true);

        if (projects.hasReservations(projectId)) {
            throw new HubException(ErrorCode.CONFLICT, "仍有未结算任务，不能归档项目");
        }
        projects.archive(projectId);
        projects.audit(
                projectId,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "PROJECT_ARCHIVED",
                projectId);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<MemberVO> members(
            String projectId,
            int page,
            int pageSize) {
        access.require(projectId, Permission.PROJECT_READ);
        return new PageVO<>(
                ProjectConverter.members(
                        projects.members(projectId, pageSize, (long) (page - 1) * pageSize)),
                projects.memberCount(projectId),
                page,
                pageSize);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public MemberVO addMember(String projectId, MemberWriteRequest request) {
        access.require(projectId, Permission.PROJECT_MANAGE, true);
        var user =
                UserAccountConverter.account(users.findByEmail(request.getEmail()))
                        .orElseThrow(
                                () -> new HubException(ErrorCode.NOT_FOUND,
                                        "未找到邮箱已确认的组织账号，请由账号管理员核对后签发邀请或创建账号"));

        if (projects.role(projectId, user.getId()).isPresent()) {
            throw new HubException(ErrorCode.CONFLICT, "该账号已是项目成员");
        }
        projects.addMember(projectId, user.getId(), request.getRole());
        projects.audit(
                projectId,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "MEMBER_ADDED",
                user.getId());

        return new MemberVO(user.getId(), user.getName(), user.getEmail(), request.getRole());
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public MemberVO changeRole(
            String projectId,
            String subjectId,
            MemberRoleRequest request) {
        access.require(projectId, Permission.PROJECT_MANAGE, true);
        protectAdmin(projectId, subjectId, request.getRole());
        var user =
                UserAccountConverter.account(users.findById(subjectId))
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "成员不存在"));
        projects.changeRole(projectId, subjectId, request.getRole());
        projects.audit(
                projectId,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "MEMBER_ROLE_CHANGED",
                subjectId);

        return new MemberVO(user.getId(), user.getName(), user.getEmail(), request.getRole());
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public void removeMember(String projectId, String subjectId) {
        access.require(projectId, Permission.PROJECT_MANAGE, true);
        protectAdmin(projectId, subjectId, null);

        if (projects.hasSubjectReservations(projectId, subjectId)) {
            throw new HubException(ErrorCode.CONFLICT, "该成员仍有未结算任务，暂不能移除");
        }
        projects.removeMember(projectId, subjectId);
        projects.audit(
                projectId,
                UUID.randomUUID().toString(),
                accounts.current().getId(),
                "MEMBER_REMOVED",
                subjectId);
    }

    /**
     * 在已锁定项目的事务内拒绝删除或降级最后有效管理员。
     *
     * @param projectId 项目标识。
     * @param subjectId 目标成员。
     * @param nextRole 新角色，删除时为空。
     */
    private void protectAdmin(
            String projectId,
            String subjectId,
            ProjectRole nextRole) {
        var current =
                projects.role(projectId, subjectId)
                        .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "项目成员不存在"));

        if (current == ProjectRole.PROJECT_ADMIN
                && nextRole != ProjectRole.PROJECT_ADMIN
                && UserAccountConverter.account(users.findById(subjectId))
                        .filter(localValue -> localValue.isEnabled())
                        .isPresent()
                && projects.adminCount(projectId) <= 1) {
            throw new HubException(ErrorCode.CONFLICT, "不能移除或降级最后一个有效项目管理员");
        }
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public PageVO<AuditEventVO> audits(
            String projectId,
            int page,
            int pageSize) {
        // 归档操作不可抹去审计，原管理员仍可查阅；不因此开放其他归档资源。
        var subject = accounts.current();

        if (projects.role(projectId, subject.getId()).orElse(null) != ProjectRole.PROJECT_ADMIN) {
            throw new HubException(ErrorCode.FORBIDDEN, "没有查看该项目审计的权限");
        }

        return new PageVO<>(
                ProjectConverter.audits(
                        projects.audits(projectId, pageSize, (long) (page - 1) * pageSize)),
                projects.auditCount(projectId),
                page,
                pageSize);
    }

    /**
     * 将内部项目载体转换为当前主体视图。
     *
     * @param row 已授权的项目。
     * @return 项目响应。
     */
    private ProjectVO view(ProjectRow row) {
        return new ProjectVO(
                row.getId(),
                row.getName(),
                row.getDescription(),
                row.getRole(),
                access.permissions(row.getRole()),
                row.getCreatedAt());
    }
}
