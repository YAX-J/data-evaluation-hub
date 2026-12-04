package com.hub.controlplane.controller.project;

import com.hub.controlplane.service.project.ProjectService;
import com.hub.controlplane.service.project.QuotaService;
import com.hub.core.dto.project.MemberRoleRequest;
import com.hub.core.dto.project.MemberWriteRequest;
import com.hub.core.dto.project.ProjectWriteRequest;
import com.hub.core.dto.project.QuotaWriteRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.project.AuditEventVO;
import com.hub.core.vo.project.MemberVO;
import com.hub.core.vo.project.ProjectVO;
import com.hub.core.vo.project.QuotaVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 项目资源边界；控制器只接收参数，事务与 RBAC 在服务层执行。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects")
public class ProjectController {

    /** 项目及成员服务。 */
    private final ProjectService projects;

    /** 真实配额账本。 */
    private final QuotaService quotas;

    /**
     * 分页读取当前账号被授权的项目。
     *
     * @param page 页码。
     * @param pageSize 页大小。
     * @param query 名称子串。
     * @return 已授权项目页。
     */
    @GetMapping
    public PageVO<ProjectVO> list(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(defaultValue = "") String query) {
        return projects.list(page, pageSize, query);
    }

    /**
     * 创建项目及首个项目管理员。
     *
     * @param request 项目资料。
     * @return 新项目。
     */
    @PostMapping
    public ProjectVO create(@Valid @RequestBody ProjectWriteRequest request) {
        return projects.create(request);
    }

    /**
     * 读取已授权项目。
     *
     * @param projectId 项目标识。
     * @return 项目信息。
     */
    @GetMapping("/{projectId}")
    public ProjectVO get(@PathVariable String projectId) {
        return projects.get(projectId);
    }

    /**
     * 完整更新项目名称及说明。
     *
     * @param projectId 项目标识。
     * @param request 新资料。
     * @return 更新后项目。
     */
    @PutMapping("/{projectId}")
    public ProjectVO update(
            @PathVariable String projectId,
            @Valid @RequestBody ProjectWriteRequest request) {
        return projects.update(projectId, request);
    }

    /**
     * 归档项目，保留历史资产及审计。
     *
     * @param projectId 项目标识。
     */
    @DeleteMapping("/{projectId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void archive(@PathVariable String projectId) {
        projects.archive(projectId);
    }

    /**
     * 稳定分页读取真实成员。
     *
     * @param projectId 项目标识。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 成员页。
     */
    @GetMapping("/{projectId}/members")
    public PageVO<MemberVO> members(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return projects.members(projectId, page, pageSize);
    }

    /**
     * 按邮箱绑定已有账号。
     *
     * @param projectId 项目标识。
     * @param request 邮箱和角色。
     * @return 新成员。
     */
    @PostMapping("/{projectId}/members")
    public MemberVO addMember(
            @PathVariable String projectId,
            @Valid @RequestBody MemberWriteRequest request) {
        return projects.addMember(projectId, request);
    }

    /**
     * 更新成员角色。
     *
     * @param projectId 项目标识。
     * @param subjectId 成员标识。
     * @param request 新角色。
     * @return 更新后成员。
     */
    @PutMapping("/{projectId}/members/{subjectId}")
    public MemberVO changeRole(
            @PathVariable String projectId,
            @PathVariable String subjectId,
            @Valid @RequestBody MemberRoleRequest request) {
        return projects.changeRole(projectId, subjectId, request);
    }

    /**
     * 解除项目成员绑定。
     *
     * @param projectId 项目标识。
     * @param subjectId 成员标识。
     */
    @DeleteMapping("/{projectId}/members/{subjectId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(@PathVariable String projectId, @PathVariable String subjectId) {
        projects.removeMember(projectId, subjectId);
    }

    /**
     * 读取真实预算和使用量。
     *
     * @param projectId 项目标识。
     * @return 配额账本。
     */
    @GetMapping("/{projectId}/quota")
    public QuotaVO quota(@PathVariable String projectId) {
        return quotas.get(projectId);
    }

    /**
     * 修改资源上限。
     *
     * @param projectId 项目标识。
     * @param request 新上限。
     * @return 修改后配额。
     */
    @PutMapping("/{projectId}/quota")
    public QuotaVO quota(
            @PathVariable String projectId,
            @Valid @RequestBody QuotaWriteRequest request) {
        return quotas.update(projectId, request);
    }

    /**
     * 管理员读取只追加审计。
     *
     * @param projectId 项目标识。
     * @param page 页码。
     * @param pageSize 页大小。
     * @return 审计页。
     */
    @GetMapping("/{projectId}/audit-events")
    public PageVO<AuditEventVO> audits(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize) {
        return projects.audits(projectId, page, pageSize);
    }
}
