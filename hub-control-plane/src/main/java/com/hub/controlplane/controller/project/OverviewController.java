package com.hub.controlplane.controller.project;

import com.hub.controlplane.service.project.OverviewService;
import com.hub.core.vo.project.OverviewVO;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 项目概览只读入口；控制器只做边界权限前置检查，聚合与事务在服务层执行。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}")
public class OverviewController {

    /** 项目概览查询服务。 */
    private final OverviewService overviews;

    /**
     * 读取项目真实聚合与趋势。
     *
     * @param projectId 项目标识。
     * @param cookie 用户原会话，用于评测服务独立授权。
     * @return 项目概览视图。
     */
    @GetMapping("/overview")
    public OverviewVO overview(
            @PathVariable String projectId,
            @RequestHeader(value = "Cookie", required = false) String cookie) {
        return overviews.overview(projectId, cookie);
    }
}
