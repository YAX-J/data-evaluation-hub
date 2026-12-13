package com.hub.controlplane.service.project;

import com.hub.core.vo.project.OverviewVO;
import com.hub.core.vo.project.ProjectOperationsVO;
import jakarta.validation.constraints.NotBlank;

/**
 * 项目概览只读查询能力。
 *
 * <p>控制面提供统计与审计数据，评测引擎提供父级运行。缺少门禁通过率时该字段为空。
 */
public interface OverviewService {

    /**
     * 读取项目概览。
     *
     * @param projectId 项目标识。
     * @param cookie 用户原会话 Cookie。
     * @return 项目概览；无数据时计数为 0、列表为空，门禁通过率为空。
     */
    OverviewVO overview(@NotBlank String projectId, String cookie);

    /**
     * 读取项目运维指标和当前告警。
     *
     * @param projectId 项目。
     * @param cookie 用户会话。
     * @return 管理员监控快照。
     */
    ProjectOperationsVO operations(@NotBlank String projectId, String cookie);
}
