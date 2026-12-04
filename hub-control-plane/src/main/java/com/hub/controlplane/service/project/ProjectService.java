package com.hub.controlplane.service.project;

import com.hub.core.dto.project.MemberRoleRequest;
import com.hub.core.dto.project.MemberWriteRequest;
import com.hub.core.dto.project.ProjectWriteRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.project.AuditEventVO;
import com.hub.core.vo.project.MemberVO;
import com.hub.core.vo.project.ProjectVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** 项目与成员治理能力；每次资源操作均在实现中显式校验 RBAC。 */
public interface ProjectService {

    /**
     * 列出当前主体的项目。
     *
     * @param page 页码。
     * @param pageSize 页大小。
     * @param query 名称字面量子串。
     * @return 已授权项目页。
     */
    PageVO<ProjectVO> list(
            @Min(1) int page,
            @Min(1) @Max(100) int pageSize,
            @NotNull @Size(max = 200) String query);

    /**
     * 创建项目并自动绑定创建者为管理员。
     *
     * @param request 项目资料。
     * @return 新项目。
     */
    ProjectVO create(@NotNull @Valid ProjectWriteRequest request);

    /**
     * 读取当前主体有权访问的项目。
     *
     * @param projectId 项目标识。
     * @return 项目视图。
     */
    ProjectVO get(@NotBlank String projectId);

    /**
     * 更新项目资料。
     *
     * @param projectId 项目标识。
     * @param request 新资料。
     * @return 更新后项目。
     */
    ProjectVO update(@NotBlank String projectId, @NotNull @Valid ProjectWriteRequest request);

    /**
     * 归档项目并保留历史资产。
     *
     * @param projectId 项目标识。
     */
    void archive(@NotBlank String projectId);

    /**
     * 分页读取项目成员。
     *
     * @param projectId 项目标识。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 成员页。
     */
    PageVO<MemberVO> members(
            @NotBlank String projectId,
            @Min(1) int page,
            @Min(1) @Max(100) int pageSize);

    /**
     * 添加已有真实组织账号。
     *
     * @param projectId 项目标识。
     * @param request 邮箱与角色。
     * @return 新成员。
     */
    MemberVO addMember(@NotBlank String projectId, @NotNull @Valid MemberWriteRequest request);

    /**
     * 修改角色并保护最后管理员。
     *
     * @param projectId 项目标识。
     * @param subjectId 目标账号。
     * @param request 新角色。
     * @return 更新后的成员。
     */
    MemberVO changeRole(
            @NotBlank String projectId,
            @NotBlank String subjectId,
            @NotNull @Valid MemberRoleRequest request);

    /**
     * 删除成员绑定并保护最后管理员。
     *
     * @param projectId 项目标识。
     * @param subjectId 目标账号。
     */
    void removeMember(@NotBlank String projectId, @NotBlank String subjectId);

    /**
     * 管理员分页读取项目审计，归档后仍可查看。
     *
     * @param projectId 项目标识。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 审计页。
     */
    PageVO<AuditEventVO> audits(
            @NotBlank String projectId,
            @Min(1) int page,
            @Min(1) @Max(100) int pageSize);
}
