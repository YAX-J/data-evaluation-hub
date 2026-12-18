package com.hub.controlplane.controller.template;

import com.hub.controlplane.service.auth.InternalScope;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.controlplane.service.template.TaskTemplateService;
import com.hub.core.bo.eval.TaskTemplateSnapshot;
import com.hub.core.dto.eval.TaskTemplateRequest;
import com.hub.core.vo.eval.TaskTemplateVO;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** 项目模板管理和内部引用边界。 */
@RestController
@RequiredArgsConstructor
@Profile("middleware")
public class TaskTemplateController {

    /** 项目模板资源。 */
    private static final String BASE = "/api/v1/projects/{projectId}/task-templates";

    /** 版本服务。 */
    private final TaskTemplateService service;

    /** 被授权的内部调用方。 */
    private final InternalServiceGuard guard;

    /**
     * 列出模板。
     *
     * @param projectId 项目。
     * @return 全部可见模板。
     */
    @GetMapping(BASE)
    public List<TaskTemplateVO> list(@PathVariable String projectId) {
        return service.list(projectId);
    }

    /**
     * 创建模板草稿。
     *
     * @param projectId 项目。
     * @param request 草稿。
     * @return 新草稿。
     */
    @PostMapping(BASE)
    public TaskTemplateVO create(@PathVariable String projectId, @Valid @RequestBody TaskTemplateRequest request) {
        return service.create(projectId, request);
    }

    /**
     * 读取单版本。
     *
     * @param projectId 项目。
     * @param id 名称。
     * @param version 版本。
     * @return 模板。
     */
    @GetMapping(BASE + "/{id}/{version}")
    public TaskTemplateVO get(@PathVariable String projectId, @PathVariable String id, @PathVariable String version) {
        return service.get(projectId, id, version, false);
    }

    /**
     * 发布指定版本。
     *
     * @param projectId 项目。
     * @param id 名称。
     * @param version 版本。
     * @return 已发布模板。
     */
    @PostMapping(BASE + "/{id}/{version}/publish")
    public TaskTemplateVO publish(@PathVariable String projectId, @PathVariable String id, @PathVariable String version) {
        return service.publish(projectId, id, version);
    }

    /**
     * 校验内部服务及用户权限。
     *
     * @param projectId 项目。
     * @param id 名称。
     * @param version 版本。
     * @param caller 服务名。
     * @param token 凭证。
     * @return 发布快照。
     */
    @Hidden
    @GetMapping("/internal/v1/projects/{projectId}/task-templates/{id}/{version}")
    public TaskTemplateSnapshot snapshot(@PathVariable String projectId, @PathVariable String id,
            @PathVariable String version, @RequestHeader("X-Hub-Service") String caller,
            @RequestHeader("X-Hub-Service-Token") String token) {
        guard.require(InternalScope.EVALUATION_REFERENCE, caller, token);
        return service.get(projectId, id, version, true).getSnapshot();
    }
}
