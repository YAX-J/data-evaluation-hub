package com.hub.eval.controller.gate;

import com.hub.core.dto.gate.GateConfigurationRequest;
import com.hub.core.dto.gate.GateRunRequest;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.gate.GateAuditVO;
import com.hub.core.vo.gate.GateSummaryVO;
import com.hub.core.vo.gate.GateConfigurationVO;
import com.hub.eval.gate.GateService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 项目质量门禁策略和不可变判定记录。 */
@Profile("middleware")
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}")
public class GateController {

    /** 项目门禁服务。 */
    private final GateService gates;

    /**
     * 分页读取项目策略。
     *
     * @param projectId 项目。
     * @param query 名称筛选。
     * @param page 页码。
     * @param pageSize 页大小。
     * @param http 当前会话。
     * @return 策略页。
     */
    @GetMapping("/gates")
    public PageVO<GateConfigurationVO> list(
            @PathVariable String projectId, @RequestParam(defaultValue = "") @Size(max = 200) String query,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize, HttpServletRequest http) {
        return gates.policies(projectId, query, page, pageSize, http);
    }

    /**
     * 创建同项目套件的门禁策略。
     *
     * @param projectId 项目。
     * @param body 新策略。
     * @param http 当前会话。
     * @return 已保存策略。
     */
    @PostMapping("/gates")
    public GateConfigurationVO create(
            @PathVariable String projectId, @Valid @RequestBody GateConfigurationRequest body, HttpServletRequest http) {
        return gates.save(projectId, null, body, http);
    }

    /**
     * 读取策略详情。
     *
     * @param projectId 项目。
     * @param policyId 策略。
     * @param http 当前会话。
     * @return 已保存策略。
     */
    @GetMapping("/gates/{policyId}")
    public GateConfigurationVO policy(
            @PathVariable String projectId, @PathVariable String policyId, HttpServletRequest http) {
        return gates.policy(projectId, policyId, http);
    }

    /**
     * 更新规则或基线，保留历史判定。
     *
     * @param projectId 项目。
     * @param policyId 策略。
     * @param body 当前策略配置。
     * @param http 当前会话。
     * @return 已更新策略。
     */
    @PutMapping("/gates/{policyId}")
    public GateConfigurationVO update(
            @PathVariable String projectId, @PathVariable String policyId,
            @Valid @RequestBody GateConfigurationRequest body, HttpServletRequest http) {
        return gates.save(projectId, policyId, body, http);
    }

    /**
     * 幂等执行门禁。
     *
     * @param projectId 项目。
     * @param policyId 策略。
     * @param key 请求幂等键。
     * @param body 评测任务与审计来源。
     * @param http 当前会话。
     * @return 持久化审计。
     */
    @PostMapping("/gates/{policyId}/evaluate")
    public GateAuditVO run(
            @PathVariable String projectId, @PathVariable String policyId, @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody GateRunRequest body, HttpServletRequest http) {
        return gates.run(projectId, policyId, key, body, http);
    }

    /**
     * 分页读取项目不可变审计。
     *
     * @param projectId 项目。
     * @param page 页码。
     * @param pageSize 页大小。
     * @param http 当前会话。
     * @return 判定记录页。
     */
    @GetMapping("/gate-results")
    public PageVO<GateAuditVO> results(
            @PathVariable String projectId, @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int pageSize, HttpServletRequest http) {
        return gates.audits(projectId, page, pageSize, http);
    }

    /**
     * 读取项目门禁通过数和判定总数。
     *
     * @param projectId 项目。
     * @param http 当前请求。
     * @return 近 14 天判定汇总。
     */
    @GetMapping("/gate-results/summary")
    public GateSummaryVO summary(@PathVariable String projectId, HttpServletRequest http) {
        return gates.summary(projectId, http);
    }

    /**
     * 读取项目不可变审计详情。
     *
     * @param projectId 项目。
     * @param executionId 判定记录。
     * @param http 当前会话。
     * @return 持久化审计。
     */
    @GetMapping("/gate-results/{executionId}")
    public GateAuditVO result(
            @PathVariable String projectId, @PathVariable String executionId, HttpServletRequest http) {
        return gates.audit(projectId, executionId, http);
    }
}
