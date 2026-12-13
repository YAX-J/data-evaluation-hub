package com.hub.eval.service.eval;

import com.hub.core.enums.Permission;
import com.hub.eval.mapper.sut.InferenceCheckpointMapper;
import com.hub.infra.security.ProjectAuthorizationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/** 独立校验项目管理员身份后读取评测服务的分析投递积压。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class AnalyticsBacklogService {

    /** 评测侧断点。 */
    private final InferenceCheckpointMapper checkpoints;

    /**
     * 查询待投递的最新样本修订。
     *
     * @param project 项目。
     * @param request 经过项目授权过滤器的请求。
     * @return 积压数。
     */
    public long pending(@NotBlank String project, HttpServletRequest request) {
        ProjectAuthorizationFilter.require(request, project, Permission.PROJECT_MANAGE);
        return checkpoints.pendingCount(project);
    }
}
