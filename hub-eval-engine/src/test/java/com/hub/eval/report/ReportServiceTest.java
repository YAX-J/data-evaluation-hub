package com.hub.eval.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.eval.analytics.ReportQueries;
import com.hub.eval.mapper.report.ReportScopeStore;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import com.hub.infra.security.AuthorizationProperties;
import java.time.OffsetDateTime;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;

/** 验证报告、对比和难例操作的评测作用域。 */
class ReportServiceTest {

    /**
     * 同项目不同套件在查询子任务和分析仓库之前即被拒绝。
     */
    @Test
    void rejectsComparisonAcrossSuites() {
        var evaluations = mock(EvaluationStore.class);
        var control = mock(ControlPlaneClient.class);
        var queries = mock(ReportQueries.class);
        var beans = new StaticListableBeanFactory(Map.of("queries", queries));
        var reports = new ReportService(evaluations, mock(SutRegistryMapper.class), mock(ReportScopeStore.class),
                beans.getBeanProvider(ReportQueries.class), control, new AuthorizationProperties(), new ObjectMapper(),
                new ReportPricing.Properties());
        when(evaluations.run("project", "baseline")).thenReturn(run("baseline", "suite-a"));
        when(evaluations.run("project", "candidate")).thenReturn(run("candidate", "suite-b"));
        var request = new MockHttpServletRequest();
        request.setAttribute("hub.authorizedProject", "project");
        request.setAttribute("hub.authorizedPermission", Permission.PROJECT_READ);

        var error = assertThrows(HubException.class, () -> reports.compare(
                "project", "candidate", "baseline", null, null, null, 1, 10, request));
        assertEquals(ErrorCode.INVALID_ARGUMENT, error.getErrorCode());
        verifyNoInteractions(queries, control);
    }

    /**
     * 创建属于指定套件的固定评测运行。
     *
     * @param id 评测标识。
     * @param suite 套件标识。
     * @return 固定评测运行。
     */
    private EvalRunSnapshot run(String id, String suite) {
        var request = new EvalRunRequest();
        request.setSuiteId(suite);
        return new EvalRunSnapshot(id, request, "hash", Map.of(), OffsetDateTime.now());
    }
}
