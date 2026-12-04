package com.hub.controlplane.service.credential;

import com.hub.core.dto.credential.CredentialWriteRequest;
import com.hub.core.dto.registry.ResourceStatusRequest;
import com.hub.core.dto.registry.RevisionRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.credential.CredentialVO;
import com.hub.core.vo.credential.VaultStatusVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 项目凭证生命周期接口，永不返回明文秘密。 */
public interface CredentialService {

    /**
     * 读取托管可用状态。
     *
     * @param projectId 项目。
     * @return 安全状态。
     */
    VaultStatusVO status(@NotBlank String projectId);

    /**
     * 读取安全元数据页。
     *
     * @param projectId 项目。
     * @param page 页码。
     * @param pageSize 页大小。
     * @param query 名称子串。
     * @return 凭证页。
     */
    PageVO<CredentialVO> list(
            @NotBlank String projectId,
            @Min(1) int page,
            @Min(1) @Max(100) int pageSize,
            @NotNull @Size(max = 200) String query);

    /**
     * 创建凭证。
     *
     * @param projectId 项目。
     * @param request 只写秘密。
     * @return 固定掩码视图。
     */
    CredentialVO create(@NotBlank String projectId, @NotNull @Valid CredentialWriteRequest request);

    /**
     * 替换秘密和元数据。
     *
     * @param projectId 项目。
     * @param id 引用。
     * @param request 修订及新秘密。
     * @return 固定掩码视图。
     */
    CredentialVO replace(
            @NotBlank String projectId,
            @NotBlank String id,
            @NotNull @Valid CredentialWriteRequest request);

    /**
     * 修改状态。
     *
     * @param projectId 项目。
     * @param id 引用。
     * @param request 期望修订和状态。
     * @return 固定掩码视图。
     */
    CredentialVO changeStatus(
            @NotBlank String projectId,
            @NotBlank String id,
            @NotNull @Valid ResourceStatusRequest request);

    /**
     * 使用活动主密钥重包。
     *
     * @param projectId 项目。
     * @param id 稳定引用。
     * @param request 期望修订。
     * @return 固定掩码视图。
     */
    CredentialVO rewrap(
            @NotBlank String projectId,
            @NotBlank String id,
            @NotNull @Valid RevisionRequest request);

    /**
     * 校验任务中的引用及使用权，认证密文但不返回秘密。
     *
     * @param projectId 项目。
     * @param id 引用。
     * @return 安全元数据。
     */
    CredentialVO validateReference(@NotBlank String projectId, @NotBlank String id);
}
