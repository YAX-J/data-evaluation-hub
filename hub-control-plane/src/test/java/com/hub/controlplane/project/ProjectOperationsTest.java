package com.hub.controlplane.project;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.hub.clients.eval.EvaluationClient;
import com.hub.controlplane.config.OperationsProperties;
import com.hub.controlplane.mapper.task.TaskMapper;
import com.hub.controlplane.service.impl.project.OverviewServiceImpl;
import com.hub.controlplane.service.project.ProjectAccessService;
import com.hub.core.bo.ProjectTaskMetrics;
import com.hub.core.enums.Permission;
import feign.FeignException;
import org.junit.jupiter.api.Test;

/** 项目监控阈值和不可用状态必须在管理员权限内判定。 */
class ProjectOperationsTest {

    /** 控制面查询边界。 */
    private final TaskMapper tasks = mock(TaskMapper.class);

    /** 权限策略。 */
    private final ProjectAccessService access = mock(ProjectAccessService.class);

    /** 评测端远程契约。 */
    private final EvaluationClient eval = mock(EvaluationClient.class);

    /** 其余概览依赖不参与监控查询。 */
    private final OverviewServiceImpl service =
            new OverviewServiceImpl(null, tasks, null, access, eval, new OperationsProperties());

    /** 样本数与阈值恰好达到边界时触发，并在下一次采样恢复后解除。 */
    @Test
    void alertsAndRecoversOnFreshData() {
        var row = new ProjectTaskMetrics();
        row.setQueued(1);
        row.setOldestWaitSeconds(300);
        row.setExpiredLeases(1);
        row.setP95DurationSeconds(3600L);
        row.setFinished(10);
        row.setFailed(1);
        row.setFeedbackFailures(1);
        row.setOverageTokens(2);
        when(tasks.operations("p")).thenReturn(row, new ProjectTaskMetrics());
        when(eval.pendingAnalytics("p", "session")).thenReturn(100L, 0L);
        var snapshot = service.operations("p", "session");
        assertThat(snapshot.getFailureRate()).isEqualByComparingTo("0.1");
        assertThat(snapshot.getAlerts()).containsExactly("QUEUE_DELAY", "EXPIRED_LEASE", "SLOW_TASKS",
                "HIGH_FAILURE_RATE", "TOKEN_OVERAGE", "FEEDBACK_FAILURE", "ANALYTICS_BACKLOG");
        var recovered = service.operations("p", "session");
        assertThat(recovered.getAlerts()).isEmpty();
        assertThat(recovered.getFailureRate()).isNull();
        assertThat(recovered.getPendingAnalytics()).isZero();
    }

    /** 小样本失败不据此判断失败率异常，远端失联仍须告警。 */
    @Test
    void distinguishesMissingFromZero() {
        var row = new ProjectTaskMetrics();
        row.setFinished(1);
        row.setFailed(1);
        when(tasks.operations("p")).thenReturn(row);
        when(eval.pendingAnalytics("p", "session")).thenThrow(mock(FeignException.class));
        assertThat(service.operations("p", "session").getAlerts()).containsExactly("ANALYTICS_UNAVAILABLE");
        assertThat(service.operations("p", null).getPendingAnalytics()).isNull();
    }

    /** 权限不符时不能访问本地统计或远端积压。 */
    @Test
    void rejectsBeforeAnyRead() {
        doThrow(new SecurityException()).when(access).require("p", Permission.PROJECT_MANAGE);
        assertThrows(SecurityException.class, () -> service.operations("p", "session"));
        verifyNoInteractions(tasks, eval);
    }
}
