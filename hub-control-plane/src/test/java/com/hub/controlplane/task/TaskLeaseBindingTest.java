package com.hub.controlplane.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.hub.controlplane.config.TaskExecutionProperties;
import com.hub.controlplane.entity.auth.UserAccountEntity;
import com.hub.controlplane.entity.project.ProjectEntity;
import com.hub.controlplane.entity.task.TaskEntity;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.controlplane.mapper.project.ProjectMapper;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.controlplane.service.auth.InternalCaller;
import com.hub.controlplane.service.impl.task.TaskServiceImpl;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.controlplane.service.project.QuotaService;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.core.dto.task.TaskClaimRequest;
import com.hub.core.dto.task.TaskUpdateRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.ProjectRole;
import com.hub.core.enums.TaskStatus;
import com.hub.core.enums.TaskType;
import com.hub.core.exception.HubException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 验证 Worker 租约严格绑定项目、任务与当前代次，旧租约和跨项目任务都被拒绝。 */
class TaskLeaseBindingTest {

    /** 测试项目。 */
    private static final String PROJECT = "project-a";

    /** 另一个项目，用于验证路径项目不会被任务自身项目覆盖。 */
    private static final String OTHER_PROJECT = "project-b";

    /** 测试任务。 */
    private static final String TASK = "task-a";

    /** 当前代次随机租约。 */
    private static final String CURRENT_LEASE = "current-lease-token-at-least-24-chars";

    /** 上一代次已失效租约。 */
    private static final String RETIRED_LEASE = "retired-lease-token-at-least-24-chars";

    /** 任务创建者。 */
    private static final String USER = "user-a";

    /** 固定 UTC 时钟，避免租约到期时间漂移。 */
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-08T00:00:00Z"), ZoneOffset.UTC);

    /** 任务持久化。 */
    private final TaskMapper tasks = mock(TaskMapper.class);

    /** 同步请求授权。 */
    private final ProjectAccessService access = mock(ProjectAccessService.class);

    /** 当前提交者。 */
    private final AccountService accounts = mock(AccountService.class);

    /** 项目与成员数据。 */
    private final ProjectMapper projects = mock(ProjectMapper.class);

    /** 组织账号数据。 */
    private final UserAccountMapper users = mock(UserAccountMapper.class);

    /** 配额服务。 */
    private final QuotaService quotas = mock(QuotaService.class);

    /** 被测状态机。 */
    private final TaskServiceImpl service =
            new TaskServiceImpl(
                    tasks,
                    access,
                    accounts,
                    projects,
                    users,
                    quotas,
                    CLOCK,
                    new TaskExecutionProperties());

    /**
     * 用当前有效租约摘要和未到期租约构造运行中任务。
     *
     * @param projectId 任务所属项目。
     * @return 运行中的持久化实体。
     */
    private TaskEntity runningTask(String projectId) {
        return TaskEntity.builder()
                .id(TASK)
                .projectId(projectId)
                .createdBy(USER)
                .name("测试任务")
                .type(TaskType.EVALUATION.name())
                .status(TaskStatus.RUNNING.name())
                .payload("{}")
                .checkpoint("{}")
                .cost(BigDecimal.ZERO)
                .leaseHash(TaskRules.digest(CURRENT_LEASE))
                .leaseUntil(OffsetDateTime.now(CLOCK).plusSeconds(60))
                .build();
    }

    /** 旧租约即使格式正确也必须被拒绝，不能重新领取或重复执行。 */
    @Test
    void rejectsRetiredLeaseToken() {
        when(projects.find(PROJECT, true)).thenReturn(Optional.of(ProjectEntity.builder().id(PROJECT).build()));
        when(tasks.find(PROJECT, TASK, true)).thenReturn(Optional.of(runningTask(PROJECT)));

        var request =
                TaskUpdateRequest.builder()
                        .leaseToken(RETIRED_LEASE)
                        .status(TaskStatus.RUNNING)
                        .progress(10)
                        .checkpoint(Map.of("node", "first"))
                        .storageBytes(1L)
                        .tokens(1L)
                        .cost(BigDecimal.ZERO)
                        .build();

        var exception =
                assertThrows(
                        HubException.class,
                        () -> service.update(PROJECT, TASK, request));

        assertEquals(ErrorCode.CONFLICT, exception.getErrorCode());
        verify(tasks).find(PROJECT, TASK, true);
    }

    /** 远程服务申请其他服务的任务或载荷协议时，不查询队列也不返回任务载荷。 */
    @Test
    void rejectsCrossServiceClaimsBeforeReadingQueue() {
        for (var type : List.of(TaskType.EVALUATION, TaskType.GATE_EVALUATION)) {
            var request = new TaskClaimRequest("worker", List.of(type));
            assertEquals(ErrorCode.FORBIDDEN, assertThrows(HubException.class,
                    () -> service.claim(InternalCaller.PIPELINE, request)).getErrorCode());
        }
        var request = new TaskClaimRequest("worker", List.of(TaskType.PIPELINE));
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(HubException.class,
                () -> service.claim(InternalCaller.EVAL_ENGINE, request)).getErrorCode());
        request.setPayloadKind("sut-inference-v1");
        assertEquals(ErrorCode.FORBIDDEN, assertThrows(HubException.class,
                () -> service.claim(InternalCaller.PIPELINE, request)).getErrorCode());
        verifyNoInteractions(tasks);
    }

    /** 即便租约格式和值都正确，只有任务类型所属服务可以回报状态。 */
    @Test
    void rejectsCrossServiceObservationBeforeUsingLease() {
        when(projects.find(PROJECT, true)).thenReturn(Optional.of(ProjectEntity.builder().id(PROJECT).build()));
        when(tasks.find(PROJECT, TASK, true)).thenReturn(Optional.of(runningTask(PROJECT)));
        var request = TaskUpdateRequest.builder().leaseToken(CURRENT_LEASE).status(TaskStatus.RUNNING).build();

        assertEquals(ErrorCode.FORBIDDEN, assertThrows(HubException.class,
                () -> service.update(InternalCaller.PIPELINE, PROJECT, TASK, request)).getErrorCode());
    }

    /** 路径项目与任务所属项目不一致时，按项目范围查询不到任务并拒绝。 */
    @Test
    void rejectsTaskIdFromAnotherProject() {
        when(projects.find(OTHER_PROJECT, true))
                .thenReturn(Optional.of(ProjectEntity.builder().id(OTHER_PROJECT).build()));
        when(tasks.find(OTHER_PROJECT, TASK, true)).thenReturn(Optional.empty());

        var exception =
                assertThrows(
                        HubException.class,
                        () -> service.requireLease(OTHER_PROJECT, TASK, CURRENT_LEASE));

        assertEquals(ErrorCode.NOT_FOUND, exception.getErrorCode());
        verify(tasks).find(eq(OTHER_PROJECT), eq(TASK), eq(true));
    }

    /** 当前租约通过项目、任务、代次和原主体权限核对。 */
    @Test
    void acceptsCurrentLeaseAfterProjectAndSubjectChecks() {
        when(projects.find(PROJECT, true)).thenReturn(Optional.of(ProjectEntity.builder().id(PROJECT).build()));
        when(projects.find(PROJECT, false)).thenReturn(Optional.of(ProjectEntity.builder().id(PROJECT).build()));
        when(tasks.find(PROJECT, TASK, true)).thenReturn(Optional.of(runningTask(PROJECT)));
        when(users.findById(USER)).thenReturn(Optional.of(UserAccountEntity.builder().id(USER).enabled(true).build()));
        when(projects.role(PROJECT, USER)).thenReturn(Optional.of(ProjectRole.DEVELOPER));
        when(access.permissions(any(ProjectRole.class)))
                .thenReturn(List.of(Permission.EVAL_WRITE, Permission.PROJECT_READ));

        var row = service.requireLease(PROJECT, TASK, CURRENT_LEASE);

        assertEquals(PROJECT, row.getProjectId());
        assertEquals(TASK, row.getView().getId());
    }
}
