package com.hub.eval.controller.sut;

import com.hub.core.dto.eval.TemplatePreviewRequest;
import com.hub.core.dto.eval.ReEvaluateRequest;
import java.util.Map;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.eval.EvalSuiteRequest;
import com.hub.core.dto.eval.RubricDefinition;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskStatus;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.eval.EvalRunVO;
import com.hub.core.vo.eval.EvalSampleScoreVO;
import com.hub.core.vo.eval.EvalSuiteVO;
import com.hub.eval.evaluator.judge.RubricCatalog;
import com.hub.eval.service.eval.AnalyticsBacklogService;
import com.hub.eval.service.eval.EvaluationService;
import com.hub.infra.security.ProjectAuthorizationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 绑定发布套件与真实推理评测的项目接口。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}")
public class EvaluationController {

    /** 套件及任务服务。 */
    private final EvaluationService service;

    /** 裁判量表持久化。 */
    private final RubricCatalog rubrics;

    /** 项目级投递监控。 */
    private final AnalyticsBacklogService backlog;

    /**
     * 读取分析投递积压，限制为本项目管理员。
     *
     * @param projectId 项目。
     * @param request 已授权请求。
     * @return 未投递样本数。
     */
    @GetMapping("/evaluations/operations/backlog")
    public long pendingAnalytics(@PathVariable String projectId, HttpServletRequest request) {
        return backlog.pending(projectId, request);
    }

    /**
     * 查询项目的真实套件分页。
     *
     * @param projectId 项目。
     * @param page 页码。
     * @param pageSize 页大小。
     * @param query 搜索词。
     * @param request 用户请求。
     * @return 套件分页。
     */
    @GetMapping("/suites")
    public PageVO<EvalSuiteVO> suites(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
            @RequestParam(defaultValue = "") @Size(max = 200) String query,
            HttpServletRequest request) {
        return service.suites(projectId, page, pageSize, query, request);
    }

    /**
     * 读取当前项目内的固定套件。
     *
     * @param projectId 项目。
     * @param suiteId 套件标识。
     * @param request 用户请求。
     * @return 不可变套件。
     */
    @GetMapping("/suites/{suiteId}")
    public EvalSuiteVO suite(@PathVariable String projectId, @PathVariable String suiteId, HttpServletRequest request) {
        return service.suite(projectId, suiteId, request);
    }

    /**
     * 创建不可变评测套件。
     *
     * @param projectId 项目。
     * @param body 固定版本配置。
     * @param request 用户会话。
     * @return 新套件。
     */
    @PostMapping("/suites")
    public EvalSuiteVO create(
            @PathVariable String projectId,
            @Valid @RequestBody EvalSuiteRequest body,
            HttpServletRequest request) {
        return service.createSuite(projectId, body, request);
    }

    /**
     * 发起正式套件评测。
     *
     * @param projectId 项目。
     * @param key 幂等键。
     * @param body 单个或多个 SUT。
     * @param request 用户会话。
     * @return 实际任务。
     */
    @PostMapping("/evaluations")
    public EvalRunVO submit(
            @PathVariable String projectId,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody EvalRunRequest body,
            HttpServletRequest request) {
        return service.submit(projectId, key, body, request);
    }

    /**
     * 查询聚合评测列表。
     *
     * @param projectId 项目。
     * @param page 页码。
     * @param pageSize 页大小。
     * @param query 搜索词。
     * @param status 可选的父级评测状态。
     * @param suiteId 可选的固定套件标识。
     * @param sutId 可选的被测版本标识。
     * @param request 用户会话。
     * @return 项目评测分页。
     */
    @GetMapping("/evaluations")
    public PageVO<EvalRunVO> runs(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int pageSize,
            @RequestParam(defaultValue = "") @Size(max = 200) String query,
            @RequestParam(required = false) TaskStatus status,
            @RequestParam(required = false) @Size(min = 1, max = 128) String suiteId,
            @RequestParam(required = false) @Size(min = 1, max = 128) String sutId,
            HttpServletRequest request) {
        return service.runs(projectId, page, pageSize, query, status, suiteId, sutId, request);
    }

    /**
     * 查询一项评测的真实进度。
     *
     * @param projectId 项目。
     * @param id 任务。
     * @param request 用户会话。
     * @return 聚合进度。
     */
    @GetMapping("/evaluations/{id}")
    public EvalRunVO run(@PathVariable String projectId, @PathVariable String id, HttpServletRequest request) {
        return service.run(projectId, id, request);
    }

    /**
     * 分页查询评测样本及实际指标得分。
     *
     * @param projectId 项目。
     * @param id 评测任务。
     * @param page 页码。
     * @param pageSize 页大小。
     * @param request 用户会话。
     * @return 样本评分。
     */
    @GetMapping("/evaluations/{id}/scores")
    public PageVO<EvalSampleScoreVO> scores(
            @PathVariable String projectId,
            @PathVariable String id,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize,
            HttpServletRequest request) {
        return service.scores(projectId, id, page, pageSize, request);
    }

    /**
     * 取消实际子任务、恢复断点或重新分发未提交的子任务。
     *
     * @param projectId 项目。
     * @param id 任务。
     * @param action 操作。
     * @param request 用户会话。
     * @return 更新后的进度。
     */
    @PostMapping("/evaluations/{id}/{action:cancel|resume}")
    public EvalRunVO command(
            @PathVariable String projectId,
            @PathVariable String id,
            @PathVariable String action,
            HttpServletRequest request) {
        return service.command(projectId, id, action, request);
    }

    /**
     * 列出可用裁判量表。
     *
     * @param projectId 项目。
     * @param request 用户会话。
     * @return 项目可用量表。
     */
    @GetMapping("/evaluations/rubrics")
    public List<RubricDefinition> rubricVersions(@PathVariable String projectId, HttpServletRequest request) {
        ProjectAuthorizationFilter.require(request, projectId, Permission.PROJECT_READ);
        return rubrics.list(projectId);
    }

    /**
     * 发布量表新版本。
     *
     * @param projectId 项目。
     * @param body 版本化量表。
     * @param request 用户会话。
     * @return 已发布版本。
     */
    @PostMapping("/evaluations/rubrics")
    @ResponseStatus(HttpStatus.CREATED)
    public RubricDefinition publish(
            @PathVariable String projectId,
            @Valid @RequestBody RubricDefinition body,
            HttpServletRequest request) {
        ProjectAuthorizationFilter.require(request, projectId, Permission.EVAL_WRITE);
        return rubrics.publish(projectId, body);
    }

    /**
     * 预览模板投影。
     *
     * @param projectId 项目。
     * @param body 预览参数。
     * @param http 请求。
     * @return 安全投影。
     */
    @PostMapping("/suites/template-preview")
    public Map<String, Object> preview(@PathVariable String projectId, @Valid @RequestBody TemplatePreviewRequest body,
            HttpServletRequest http) {
        return service.preview(projectId, body, http);
    }

    /**
     * 基于历史预测另建评分任务。
     *
     * @param projectId 项目。
     * @param id 来源任务。
     * @param key 幂等键。
     * @param body 重评请求。
     * @param http 请求。
     * @return 新任务。
     */
    @PostMapping("/evaluations/{id}/re-evaluate")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public EvalRunVO reEvaluate(@PathVariable String projectId, @PathVariable String id,
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody ReEvaluateRequest body,
            HttpServletRequest http) {
        return service.reEvaluate(projectId, id, key, body.getSuiteId(), http);
    }
}
