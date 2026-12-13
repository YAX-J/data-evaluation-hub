package com.hub.eval.service.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.eval.config.EvalProjectPermissionResolver;
import com.hub.eval.mapper.sut.InferenceCheckpointMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 确保评测端积压接口无法经直接请求绕开项目授权。 */
class AnalyticsBacklogServiceTest {

    /** 仅本项目管理权限可以读取断点聚合，不抬高普通评测查询的权限。 */
    @Test
    void requiresMatchingAdminScope() {
        var resolver = new EvalProjectPermissionResolver();
        String base = "/api/v1/projects/p/evaluations/";
        assertEquals(Permission.PROJECT_MANAGE, resolver.resolve("GET", base + "operations/backlog"));
        assertEquals(Permission.PROJECT_READ, resolver.resolve("GET", base + "run/report"));
        var checkpoints = mock(InferenceCheckpointMapper.class);
        var service = new AnalyticsBacklogService(checkpoints);
        var request = new MockHttpServletRequest();
        request.setAttribute("hub.authorizedProject", "p");
        request.setAttribute("hub.authorizedPermission", Permission.PROJECT_READ);
        assertThrows(HubException.class, () -> service.pending("p", request));
        request.setAttribute("hub.authorizedPermission", Permission.PROJECT_MANAGE);
        assertThrows(HubException.class, () -> service.pending("other", request));
        verifyNoInteractions(checkpoints);
        when(checkpoints.pendingCount("p")).thenReturn(22L);
        assertEquals(22, service.pending("p", request));
    }
}
