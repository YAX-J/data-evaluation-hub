package com.hub.controlplane.project;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.hub.controlplane.converter.project.ProjectConverter;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.bo.auth.UserAccount;
import com.hub.core.bo.project.ProjectRow;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.ProjectRole;
import com.hub.core.exception.HubException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** 验证四角色权限矩阵、项目隔离和组织管理员不越权。 */
@ExtendWith(MockitoExtension.class)
class ProjectAccessServiceTest {

    /** 项目数据源替身。 */
    @Mock
    private ProjectMapper projects;

    /** 已认证主体替身。 */
    @Mock
    private AccountService accounts;

    /** 被测服务层授权入口。 */
    @InjectMocks
    private ProjectAccessService access;

    /**
     * 验证每个项目角色都只能获得明确声明的项目权限。
     *
     * @param role 当前项目角色。
     */
    @ParameterizedTest
    @EnumSource(ProjectRole.class)
    void verifiesEveryPermissionForEachRole(ProjectRole role) {
        var subject = UserAccount.builder().id("u").enabled(true).platformAdmin(true).build();
        when(accounts.current()).thenReturn(subject);
        when(projects.find("p", false))
                .thenReturn(
                        Optional.of(
                                ProjectConverter.entity(
                                        new ProjectRow(
                                                "p",
                                                "项目",
                                                "",
                                                OffsetDateTime.now(),
                                                null,
                                                false))));
        when(projects.role("p", "u")).thenReturn(Optional.of(role));
        var expected =
                switch (role) {
                    case PROJECT_ADMIN ->
                            Set.of(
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
                            Set.of(
                                    Permission.PROJECT_READ,
                                    Permission.DATASET_WRITE,
                                    Permission.PIPELINE_WRITE,
                                    Permission.EVAL_WRITE,
                                    Permission.SUT_WRITE,
                                    Permission.CREDENTIAL_USE);
                    case EVALUATOR ->
                            Set.of(
                                    Permission.PROJECT_READ,
                                    Permission.EVAL_WRITE,
                                    Permission.ARENA_REVIEW,
                                    Permission.CREDENTIAL_USE);
                    case VIEWER -> Set.of(Permission.PROJECT_READ);
                };
        for (var permission : Permission.values()) {
            if (expected.contains(permission)) {
                assertEquals(role, access.require("p", permission).getRole());
            } else {
                assertEquals(
                        ErrorCode.FORBIDDEN,
                        assertThrows(HubException.class, () -> access.require("p", permission))
                                .getErrorCode());
            }
        }
    }

    /** 组织账号管理员没有成员绑定时仍不能查看其他私有项目。 */
    @Test
    void rejectsCrossProjectAccessEvenForPlatformAdministrator() {
        when(accounts.current())
                .thenReturn(
                        UserAccount.builder()
                                .id("admin")
                                .enabled(true)
                                .platformAdmin(true)
                                .build());
        when(projects.find("private", false)).thenReturn(Optional.empty());
        when(projects.role("private", "admin")).thenReturn(Optional.empty());
        assertEquals(
                ErrorCode.FORBIDDEN,
                assertThrows(
                                HubException.class,
                                () -> access.require("private", Permission.PROJECT_READ))
                        .getErrorCode());
    }

    /** 已归档项目不会因为历史成员关系而继续开放业务访问。 */
    @Test
    void rejectsArchivedProject() {
        when(accounts.current()).thenReturn(UserAccount.builder().id("u").build());
        when(projects.find("p", false))
                .thenReturn(
                        Optional.of(
                                ProjectConverter.entity(
                                        new ProjectRow(
                                                "p", "项目", "", OffsetDateTime.now(), null, true))));
        when(projects.role("p", "u")).thenReturn(Optional.of(ProjectRole.PROJECT_ADMIN));
        assertEquals(
                ErrorCode.NOT_FOUND,
                assertThrows(HubException.class, () -> access.require("p", Permission.PROJECT_READ))
                        .getErrorCode());
    }

    /** 未认证请求不应触及项目元数据。 */
    @Test
    void rejectsUnauthenticatedAccessBeforeDataLookup() {
        when(accounts.current()).thenThrow(new HubException(ErrorCode.UNAUTHENTICATED, "请先登录"));
        assertThrows(HubException.class, () -> access.require("p", Permission.PROJECT_READ));
        verifyNoInteractions(projects);
    }

    /** 三种配额写锁都须校验成员，降为只读后不能新增预占，仍可结算本人的已有预占。 */
    @Test
    void authorizesQuotaOperationsUnderTheirRespectiveLocks() {
        when(accounts.current()).thenReturn(UserAccount.builder().id("u").build());
        var row = Optional.of(ProjectConverter.entity(new ProjectRow(
                "p", "项目", "", OffsetDateTime.now(), null, false)));
        when(projects.lockForReservation("p")).thenReturn(row);
        when(projects.lockForTokenSettlement("p")).thenReturn(row);
        when(projects.find("p", true)).thenReturn(row);
        when(projects.role("p", "u")).thenReturn(Optional.of(ProjectRole.VIEWER));

        assertEquals(ErrorCode.FORBIDDEN, assertThrows(HubException.class,
                () -> access.requireReservation("p", Permission.EVAL_WRITE)).getErrorCode());
        assertEquals("u", access.requireSettlement("p", 0));
        assertEquals("u", access.requireSettlement("p", 1));

        when(projects.role("p", "u")).thenReturn(Optional.empty());
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(HubException.class,
                () -> access.requireSettlement("p", 0)).getErrorCode());
    }

    /** 空角色不能退化为只读放行。 */
    @Test
    void rejectsNullRole() {
        assertThrows(HubException.class, () -> access.permissions(null));
    }
}
