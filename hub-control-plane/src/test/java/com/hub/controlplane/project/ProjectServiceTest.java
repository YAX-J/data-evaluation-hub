package com.hub.controlplane.project;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.hub.controlplane.entity.auth.UserAccountEntity;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.impl.project.ProjectServiceImpl;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.bo.auth.UserAccount;
import com.hub.core.dto.project.MemberRoleRequest;
import com.hub.core.dto.project.MemberWriteRequest;
import com.hub.core.dto.project.ProjectWriteRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.ProjectRole;
import com.hub.core.exception.HubException;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 验证成员变更的最后管理员保护、重复绑定和缺失账号分支。 */
@ExtendWith(MockitoExtension.class)
class ProjectServiceTest {

    /** 本服务项目访问。 */
    @Mock
    private ProjectMapper projects;

    /** 当前账号。 */
    @Mock
    private AccountService accounts;

    /** 真实组织账号查询。 */
    @Mock
    private UserAccountMapper users;

    /** 服务层权限入口。 */
    @Mock
    private ProjectAccessService access;

    /** 被测事务服务。 */
    @InjectMocks
    private ProjectServiceImpl service;

    /** 最后有效管理员不能被降为只读成员。 */
    @Test
    void cannotDemoteLastAdministrator() {
        when(projects.role("p", "u")).thenReturn(Optional.of(ProjectRole.PROJECT_ADMIN));
        when(users.findById("u"))
                .thenReturn(Optional.of(UserAccountEntity.builder().id("u").enabled(true).build()));
        when(projects.adminCount("p")).thenReturn(1L);
        assertEquals(
                ErrorCode.CONFLICT,
                assertThrows(
                                HubException.class,
                                () ->
                                        service.changeRole(
                                                "p",
                                                "u",
                                                new MemberRoleRequest(ProjectRole.VIEWER)))
                        .getErrorCode());
        verify(access).require("p", Permission.PROJECT_MANAGE, true);
        verify(projects, never()).changeRole(anyString(), anyString(), any());
        verify(projects, never())
                .audit(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    /** 最后有效管理员不能被删除。 */
    @Test
    void cannotRemoveLastAdministrator() {
        when(projects.role("p", "u")).thenReturn(Optional.of(ProjectRole.PROJECT_ADMIN));
        when(users.findById("u"))
                .thenReturn(Optional.of(UserAccountEntity.builder().id("u").enabled(true).build()));
        when(projects.adminCount("p")).thenReturn(1L);
        assertThrows(HubException.class, () -> service.removeMember("p", "u"));
        verify(projects, never()).removeMember(anyString(), anyString());
    }

    /** 不存在的真实组织账号不能被伪造为已添加成员。 */
    @Test
    void missingOrganizationAccountIsNotAnInvitationSuccess() {
        when(users.findByEmail("missing@example.com")).thenReturn(Optional.empty());
        assertEquals(
                ErrorCode.NOT_FOUND,
                assertThrows(
                                HubException.class,
                                () ->
                                        service.addMember(
                                                "p",
                                                new MemberWriteRequest(
                                                        "missing@example.com", ProjectRole.VIEWER)))
                        .getErrorCode());
        verify(projects, never()).addMember(anyString(), anyString(), any());
    }

    /** 已绑定成员不能通过重复添加隐式修改角色。 */
    @Test
    void duplicateMemberReturnsConflict() {
        when(users.findByEmail("u@example.com"))
                .thenReturn(Optional.of(UserAccountEntity.builder().id("u").build()));
        when(projects.role("p", "u")).thenReturn(Optional.of(ProjectRole.VIEWER));
        assertEquals(
                ErrorCode.CONFLICT,
                assertThrows(
                                HubException.class,
                                () ->
                                        service.addMember(
                                                "p",
                                                new MemberWriteRequest(
                                                        "u@example.com",
                                                        ProjectRole.PROJECT_ADMIN)))
                        .getErrorCode());
    }

    /** 没有项目创建权限的真实账号不能创建空间。 */
    @Test
    void projectCreationRequiresOrganizationPermission() {
        when(accounts.current())
                .thenReturn(UserAccount.builder().id("u").projectCreator(false).build());
        assertEquals(
                ErrorCode.FORBIDDEN,
                assertThrows(
                                HubException.class,
                                () -> service.create(new ProjectWriteRequest("项目", "")))
                        .getErrorCode());
        verify(projects, never()).insert(anyString(), anyString(), anyString());
    }
}
