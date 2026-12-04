package com.hub.controlplane.controller.credential;

import com.hub.controlplane.service.credential.CredentialService;
import com.hub.core.dto.credential.CredentialWriteRequest;
import com.hub.core.dto.registry.ResourceStatusRequest;
import com.hub.core.dto.registry.RevisionRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.credential.CredentialVO;
import com.hub.core.vo.credential.VaultStatusVO;
import jakarta.validation.Valid;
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

/** 只写秘密的项目凭证 API，所有响应均为安全元数据。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}/credentials")
public class CredentialController {

    /** 项目凭证业务。 */
    private final CredentialService service;

    /**
     * 读取可用状态。
     *
     * @param projectId 项目。
     * @return 安全状态。
     */
    @GetMapping("/status")
    public VaultStatusVO status(@PathVariable String projectId) {
        return service.status(projectId);
    }

    /**
     * 读取凭证页。
     *
     * @param projectId 项目。
     * @param page 页码。
     * @param pageSize 页大小。
     * @param query 名称子串。
     * @return 安全元数据页。
     */
    @GetMapping
    public PageVO<CredentialVO> list(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(defaultValue = "") String query) {
        return service.list(projectId, page, pageSize, query);
    }

    /**
     * 创建凭证。
     *
     * @param projectId 项目。
     * @param request 只写秘密。
     * @return 掩码视图。
     */
    @PostMapping
    public CredentialVO create(
            @PathVariable String projectId,
            @Valid @RequestBody CredentialWriteRequest request) {
        return service.create(projectId, request);
    }

    /**
     * 替换凭证。
     *
     * @param projectId 项目。
     * @param id 引用。
     * @param request 期望修订和新秘密。
     * @return 掩码视图。
     */
    @PutMapping("/{id}")
    public CredentialVO replace(
            @PathVariable String projectId,
            @PathVariable String id,
            @Valid @RequestBody CredentialWriteRequest request) {
        return service.replace(projectId, id, request);
    }

    /**
     * 修改状态。
     *
     * @param projectId 项目。
     * @param id 引用。
     * @param request 期望修订和状态。
     * @return 掩码视图。
     */
    @PutMapping("/{id}/status")
    public CredentialVO status(
            @PathVariable String projectId,
            @PathVariable String id,
            @Valid @RequestBody ResourceStatusRequest request) {
        return service.changeStatus(projectId, id, request);
    }

    /**
     * 使用活动主密钥重包。
     *
     * @param projectId 项目。
     * @param id 引用。
     * @param request 期望修订。
     * @return 掩码视图。
     */
    @PostMapping("/{id}/rewrap")
    public CredentialVO rewrap(
            @PathVariable String projectId,
            @PathVariable String id,
            @Valid @RequestBody RevisionRequest request) {
        return service.rewrap(projectId, id, request);
    }
}
