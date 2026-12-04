package com.hub.controlplane.controller.registry;

import com.hub.controlplane.service.registry.PluginService;
import com.hub.core.dto.registry.PluginRegisterRequest;
import com.hub.core.dto.registry.PluginValidateRequest;
import com.hub.core.dto.registry.ResourceStatusRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.registry.PluginCatalogEntryVO;
import com.hub.core.vo.registry.PluginVO;
import com.hub.core.vo.registry.SchemaValidationVO;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 项目插件登记及配置校验入口。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}")
public class PluginController {

    /** 项目业务。 */
    private final PluginService service;

    /**
     * 实际执行服务目录。
     *
     * @param projectId 项目。
     * @return 真实目录。
     */
    @GetMapping("/plugin-catalog")
    public List<PluginCatalogEntryVO> catalog(@PathVariable String projectId) {
        return service.catalog(projectId);
    }

    /**
     * 登记页。
     *
     * @param projectId 项目。
     * @param page 页码。
     * @param pageSize 页大小。
     * @param query 名称。
     * @return 项目快照页。
     */
    @GetMapping("/plugins")
    public PageVO<PluginVO> list(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(defaultValue = "") String query) {
        return service.list(projectId, page, pageSize, query);
    }

    /**
     * 登记真实插件。
     *
     * @param projectId 项目。
     * @param request 目录项。
     * @return 新快照。
     */
    @PostMapping("/plugins")
    public PluginVO register(
            @PathVariable String projectId,
            @Valid @RequestBody PluginRegisterRequest request) {
        return service.register(projectId, request);
    }

    /**
     * 修改状态。
     *
     * @param projectId 项目。
     * @param id 登记引用。
     * @param request 状态及修订。
     * @return 最新快照。
     */
    @PutMapping("/plugins/{id}/status")
    public PluginVO status(
            @PathVariable String projectId,
            @PathVariable String id,
            @Valid @RequestBody ResourceStatusRequest request) {
        return service.changeStatus(projectId, id, request);
    }

    /**
     * 校验配置，不触发执行。
     *
     * @param projectId 项目。
     * @param id 登记引用。
     * @param request 配置。
     * @return 安全校验结果。
     */
    @PostMapping("/plugins/{id}/validate")
    public SchemaValidationVO validate(
            @PathVariable String projectId,
            @PathVariable String id,
            @Valid @RequestBody PluginValidateRequest request) {
        return service.validate(projectId, id, request);
    }
}
