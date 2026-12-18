package com.hub.eval.gate;

import com.hub.core.enums.BaselineMode;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.bo.gate.GateEvidence;
import com.hub.core.contract.gate.AbsoluteThresholdPolicy;
import com.hub.core.contract.gate.GatePolicy;
import com.hub.core.contract.gate.HardBlockerPolicy;
import com.hub.core.contract.gate.RelativeRegressionPolicy;
import com.hub.core.dto.gate.GateConfigurationRequest;
import com.hub.core.dto.gate.GateRunRequest;
import com.hub.core.enums.ComparisonOperator;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.RegressionUnit;
import com.hub.core.enums.TaskStatus;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.gate.GateAuditVO;
import com.hub.core.vo.gate.GateSummaryVO;
import java.time.LocalDate;
import java.time.ZoneOffset;
import com.hub.core.vo.gate.GateConfigurationVO;
import com.hub.core.vo.gate.GateRuleResult;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.eval.mapper.gate.GateStore;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.sut.SutFingerprint;
import com.hub.infra.security.AuthorizationProperties;
import com.hub.infra.security.ProjectAuthorizationFilter;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 根据固定套件和真实评测观测执行业务门禁，并写入不可变快照。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class GateService {

    /** 门禁策略与审计。 */
    private final GateStore gates;

    /** 项目评测快照和固定绑定。 */
    private final EvaluationStore evaluations;

    /** 控制面提供真实子任务完成状态。 */
    private final ControlPlaneClient control;

    /** 控制面内部授权。 */
    private final AuthorizationProperties authorization;

    /** 启用分析库时提供真实证据。 */
    private final ObjectProvider<GateAnalytics> analytics;

    /** 确定性判定。 */
    private final GateDecision decision;

    /**
     * 读取项目内的策略页。
     *
     * @param project 项目。
     * @param search 搜索值。
     * @param page 页码。
     * @param size 页大小。
     * @param http 已认证会话。
     * @return 策略页。
     */
    public PageVO<GateConfigurationVO> policies(String project, String search, int page, int size, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        return gates.policies(project, search, page, size);
    }

    /**
     * 读取项目内的策略详情。
     *
     * @param project 项目。
     * @param id 策略。
     * @param http 已认证会话。
     * @return 当前策略。
     */
    public GateConfigurationVO policy(String project, String id, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        return gates.policy(project, id);
    }

    /**
     * 保存同项目的固定套件策略。
     *
     * @param project 项目。
     * @param id 更新的策略标识，新建时为空。
     * @param request 新配置。
     * @param http 已认证会话。
     * @return 已保存配置。
     */
    public GateConfigurationVO save(String project, String id, GateConfigurationRequest request, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.GATE_WRITE);
        if (id != null) {
            var existing = gates.policy(project, id);
            if (!existing.getSuiteId().equals(request.getSuiteId())) {
                throw conflict("策略创建后必须保留原套件");
            }
        }
        evaluations.suite(project, request.getSuiteId());
        var suiteMetrics = evaluations.bindings(project, request.getSuiteId()).stream()
                .map(EvalMetricBinding::getId)
                .filter(metric -> !metric.equals("hub.judge.pairwise"))
                .collect(Collectors.toSet());
        for (var rule : request.getRules()) {
            boolean engineering = GateAnalytics.ENGINEERING.contains(rule.getMetric());
            if ((engineering && (rule.getSliceTag() != null || rule.isRequireStatisticalSignificance()))
                    || (rule.getSliceTag() != null && rule.getSliceTag().isBlank())
                    || (rule.isRequireStatisticalSignificance() && rule.getMaxRegression() == null
                    && rule.getMaxRegressionRatio() == null)) {
                throw invalid("分片限定评分指标，显著性校验还需设置相对退化规则");
            }
            if ((!engineering && !suiteMetrics.contains(rule.getMetric())) || (engineering && rule.isHardBlocker())) {
                throw invalid("规则指标须属于固定套件，逐样本红线须使用评分指标");
            }
            if (!Double.isFinite(rule.getThreshold()) || !validLimit(rule.getMaxRegression())
                    || !validLimit(rule.getMaxRegressionRatio())) {
                throw invalid("门禁规则数值必须有限，容忍度必须非负");
            }
            if (rule.getHigherIsBetter() == null && !engineering && rule.getOperator() == ComparisonOperator.EQ
                    && (rule.getMaxRegression() != null || rule.getMaxRegressionRatio() != null)) {
                throw invalid("等于阈值的评分规则需为回归判定声明指标方向");
            }
        }
        if (request.getBaselineMode() == BaselineMode.LAST_PASSED_RELEASE
                && (request.getBaselineTaskId() != null || request.getBaselineSutId() != null)) {
            throw invalid("动态基线不能指定固定任务");
        }
        if (request.getBaselineTaskId() != null) {
            var baseline = scopedRun(project, request.getSuiteId(), request.getBaselineTaskId());
            target(baseline, request.getBaselineSutId());
        } else if (request.getBaselineSutId() != null) {
            throw invalid("基线版本必须关联一个基线评测");
        }
        return gates.save(project, id == null ? UUID.randomUUID().toString() : id, request, id == null);
    }

    /**
     * 查询项目审计页。
     *
     * @param project 项目。
     * @param page 页码。
     * @param size 页大小。
     * @param http 已认证会话。
     * @return 判定记录页。
     */
    public PageVO<GateAuditVO> audits(String project, int page, int size, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        return gates.audits(project, page, size);
    }

    /**
     * 为项目概览读取含今天在内的近 14 个 UTC 自然日门禁汇总。
     *
     * @param project 项目。
     * @param http 当前请求。
     * @return 判定计数。
     */
    public GateSummaryVO summary(String project, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        var today = LocalDate.now(ZoneOffset.UTC);
        return gates.summary(project, today.minusDays(13).atStartOfDay().atOffset(ZoneOffset.UTC),
                today.plusDays(1).atStartOfDay().atOffset(ZoneOffset.UTC));
    }

    /**
     * 查询项目审计详情。
     *
     * @param project 项目。
     * @param id 执行标识。
     * @param http 已认证会话。
     * @return 判定记录。
     */
    public GateAuditVO audit(String project, String id, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        return gates.audit(project, id);
    }

    /**
     * 使用已认证项目成员身份触发门禁。
     *
     * @param project 项目。
     * @param policy 策略。
     * @param key 请求幂等键。
     * @param request 候选及审计信息。
     * @param http 已认证会话。
     * @return 已持久化的判定。
     */
    public GateAuditVO run(String project, String policy, String key, GateRunRequest request, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.GATE_WRITE);
        return evaluate(project, policy, "user:" + http.getAttribute("hub.subject"), key, request);
    }

    /**
     * 对已认证且绑定到具体项目与策略的调用执行门禁。
     *
     * @param project 认证范围接受的项目。
     * @param id 认证范围接受的策略。
     * @param actor 已认证主体。
     * @param key 相同请求使用的稳定幂等键。
     * @param request 候选及审计输入。
     * @return 已持久化的判定。
     */
    GateAuditVO evaluate(String project, String id, String actor, String key, GateRunRequest request) {
        if (key == null || key.isBlank() || key.length() > 200 || key.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid("需要有效的门禁幂等键");
        }
        validatePipeline(request.getPipelineUrl());
        String fingerprint = SutFingerprint.hash(request);
        var previous = gates.replay(project, id, actor, key, fingerprint);
        if (previous.isPresent()) {
            // 回放只复用原判定，禁止将旧审计当作绕过新训练基线的凭据。
            var audit = previous.get();
            var run = evaluations.run(project, audit.getTaskId());
            requireRelease(run, request);
            completedCandidate(project, run.getChildren().get(audit.getSutId()), run);
            return audit;
        }
        return execute(project, id, actor, key, fingerprint, request);
    }

    /**
     * 获取真实证据并写入当前固定策略的执行审计。
     *
     * @param project 项目。
     * @param id 策略。
     * @param actor 已认证主体。
     * @param key 幂等键。
     * @param fingerprint 固定请求指纹。
     * @param request 候选及来源。
     * @return 真实执行结果。
     */
    private GateAuditVO execute(String project, String id, String actor, String key, String fingerprint, GateRunRequest request) {
        var policy = gates.policy(project, id);
        if (!policy.isEnabled()) {
            throw conflict("门禁策略已停用");
        }
        var run = scopedRun(project, policy.getSuiteId(), request.getTaskId());
        String sut = target(run, request.getSutId());
        String child = run.getChildren().get(sut);
        requireRelease(run, request);
        requirePerformanceMode(policy, run);
        var actual = completedCandidate(project, child, run);
        var repository = analytics.getIfAvailable();
        if (repository == null) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "门禁分析库尚未启用");
        }
        long expected = expected(actual);
        var values = repository.find(project, child, sut, expected, policy.getRules());
        policy = resolved(project, policy, run);
        var probabilities = new LinkedHashMap<String, Double>();
        var baseline = baseline(project, policy, run, child, repository, probabilities);
        var rules = new ArrayList<GatePolicy>();
        var current = new LinkedHashMap<String, GateEvidence>();
        Map<String, GateEvidence> reference = baseline == null ? null : new LinkedHashMap<>();
        var badcases = new TreeSet<String>();

        for (int index = 0; index < policy.getRules().size(); index++) {
            var rule = policy.getRules().get(index);
            var value = values.get(index);
            var benchmark = baseline == null ? null : baseline.get(index);
            String prefix = "rule-" + (index + 1);
            rules.add(new AbsoluteThresholdPolicy(prefix + "-absolute", rule.getMetric(), rule.getOperator(), rule.getThreshold()));
            current.put(prefix + "-absolute", value);
            if (rule.isHardBlocker()) {
                rules.add(new HardBlockerPolicy(prefix + "-hard", rule.getMetric()));
                boolean fullSuite = BigDecimal.ONE.compareTo(run.getRequest().getSamplingRate()) == 0;
                current.put(prefix + "-hard", fullSuite ? value : null);
                if (value != null) {
                    badcases.addAll(value.getSampleIds());
                }
            }
            boolean higher = rule.getHigherIsBetter() == null
                    ? !GateAnalytics.ENGINEERING.contains(rule.getMetric()) && rule.getOperator() != ComparisonOperator.LTE
                    : rule.getHigherIsBetter();
            addRegression(rules, current, reference, prefix, rule.getMetric(), higher,
                    RegressionUnit.ABSOLUTE, rule.getMaxRegression(), value, benchmark);
            addRegression(rules, current, reference, prefix, rule.getMetric(), higher,
                    RegressionUnit.RATIO, rule.getMaxRegressionRatio(), value, benchmark);
        }
        var result = decision.evaluate(project, run.getId(), rules, current, reference,
                policy.getBaselineMissingBehavior(), probabilities);
        var reasons = result.getRuleResults().stream().map(this::reason).toList();
        var audit = new GateAuditVO(UUID.randomUUID().toString(), id, run.getId(), sut, policy.getBaselineTaskId(),
                result.getStatus(), null, reasons, result.getRuleResults(), badcases.stream().limit(10).toList(),
                request.getCommitSha(), request.getMrId(), request.getPipelineUrl());
        return gates.append(project, actor, key, fingerprint, policy, audit);
    }

    /**
     * 发布候选必须在提交时冻结提交号，禁止事后补签或提交预检结果。
     *
     * @param run 不可变评测运行。
     * @param request 本次流水线声明的版本。
     */
    static void requireRelease(EvalRunSnapshot run, GateRunRequest request) {
        var frozen = run.getRequest();
        if (request.getCommitSha() == null || !request.getCommitSha().matches("[0-9a-f]{40}|[0-9a-f]{64}")
                || !request.getCommitSha().equals(frozen.getCommitSha())
                || BigDecimal.ONE.compareTo(frozen.getSamplingRate()) != 0) {
            throw conflict("门禁仅接受与本次完整提交 SHA 一致的全量发布评测");
        }
    }

    /**
     * 工程指标仅允许使用真实调用模式的候选和基线。
     *
     * @param policy 当前策略。
     * @param run 待验证的评测。
     */
    static void requirePerformanceMode(GateConfigurationVO policy, EvalRunSnapshot run) {
        if (!run.getRequest().isPerformanceMode() && policy.getRules().stream()
                .anyMatch(rule -> GateAnalytics.ENGINEERING.contains(rule.getMetric()))) {
            throw conflict("工程指标门禁要求性能模式的真实调用结果");
        }
    }

    /**
     * 检查子任务终态，并让控制面重验数据证据。
     *
     * @param project 项目。
     * @param child 候选子任务。
     * @param run 固定父评测。
     * @return 仍可用的任务观测。
     */
    private TaskRunVO completedCandidate(String project, String child, EvalRunSnapshot run) {
        var actual = state(project, child);
        if (actual == null || actual.getStatus() != TaskStatus.SUCCEEDED) {
            throw conflict("候选被测版本的评测须成功完成后才能执行门禁");
        }
        var observed = actual.getCheckpoint();
        if (observed == null || !run.getRequest().getCommitSha().equals(observed.get("commitSha"))
                || !Boolean.valueOf(run.getRequest().isPerformanceMode()).equals(observed.get("performanceMode"))) {
            throw conflict("推理执行回执缺失或与发布提交、性能模式不一致");
        }
        return actual;
    }

    /**
     * 按同套件、同选样口径读取真实完成的基线。
     *
     * @param project 项目。
     * @param policy 当前固定策略。
     * @param candidate 候选评测。
     * @param child 当前候选子任务。
     * @param repository 分析查询库。
     * @param probabilities 记录已检验规则的概率。
     * @return 可比较基线，缺失时为空。
     */
    private Map<Integer, GateEvidence> baseline(
            String project, GateConfigurationVO policy, EvalRunSnapshot candidate, String child, GateAnalytics repository,
            Map<String, Double> probabilities) {
        if (policy.getBaselineTaskId() == null || policy.getRules().stream()
                .noneMatch(rule -> rule.getMaxRegression() != null || rule.getMaxRegressionRatio() != null)) {
            return null;
        }
        var run = scopedRun(project, policy.getSuiteId(), policy.getBaselineTaskId());
        if (run.getRequest().getSamplingRate().compareTo(candidate.getRequest().getSamplingRate()) != 0) {
            return null;
        }
        requirePerformanceMode(policy, run);
        String sut = target(run, policy.getBaselineSutId());
        String task = run.getChildren().get(sut);
        if (Objects.equals(task, child)) {
            return null;
        }
        var state = state(project, task);
        if (state == null || state.getStatus() != TaskStatus.SUCCEEDED) {
            return null;
        }
        var evidence = repository.find(project, task, sut, expected(state), policy.getRules());
        for (int index = 0; index < policy.getRules().size(); index++) {
            var rule = policy.getRules().get(index);
            if (rule.isRequireStatisticalSignificance()) {
                var probability = repository.probability(project, child, task, rule);
                if (probability != null) {
                    probabilities.put("rule-" + (index + 1) + "-delta", probability);
                    probabilities.put("rule-" + (index + 1) + "-ratio", probability);
                }
            }
        }
        return evidence;
    }

    /**
     * 将启用的容忍度映射为独立的核心规则。
     *
     * @param rules 固定规则。
     * @param current 当前规则观测。
     * @param reference 基线规则观测。
     * @param prefix 当前配置序号。
     * @param metric 指标。
     * @param higher 数值方向。
     * @param unit 容忍度单位。
     * @param tolerance 可选容忍度。
     * @param value 当前数值。
     * @param benchmark 基线数值。
     */
    private void addRegression(
            List<GatePolicy> rules, Map<String, GateEvidence> current, Map<String, GateEvidence> reference,
            String prefix, String metric, boolean higher, RegressionUnit unit, Double tolerance,
            GateEvidence value, GateEvidence benchmark) {
        if (tolerance == null) {
            return;
        }
        String id = prefix + (unit == RegressionUnit.ABSOLUTE ? "-delta" : "-ratio");
        rules.add(new RelativeRegressionPolicy(id, metric, unit, tolerance, higher));
        current.put(id, value);
        if (reference != null) {
            reference.put(id, benchmark);
        }
    }

    /**
     * 读取同项目同套件评测。
     *
     * @param project 项目。
     * @param suite 固定套件。
     * @param id 评测任务。
     * @return 固定评测快照。
     */
    private EvalRunSnapshot scopedRun(String project, String suite, String id) {
        var run = evaluations.run(project, id);
        if (!suite.equals(run.getRequest().getSuiteId())) {
            throw conflict("门禁、候选和基线须使用同一套件");
        }
        return run;
    }

    /**
     * 选择一个确定的被测版本。
     *
     * @param run 固定评测。
     * @param requested 可选被测版本。
     * @return 登记版本 ID。
     */
    private String target(EvalRunSnapshot run, String requested) {
        var targets = run.getRequest().getSutIds();
        if (requested != null && targets.contains(requested)) {
            return requested;
        }
        if (requested == null && targets.size() == 1) {
            return targets.getFirst();
        }
        throw invalid("请选择该评测中明确的被测版本");
    }

    /**
     * 读取固定子任务的公开观测。
     *
     * @param project 项目。
     * @param child 子任务。
     * @return 实际观测或缺失。
     */
    private TaskRunVO state(String project, String child) {
        if (child == null) {
            return null;
        }
        try {
            return control.gateEvidence(authorization.getInternalToken(), project, child);
        } catch (FeignException.NotFound exception) {
            return null;
        }
    }

    /**
     * 读取 Worker 上报的实际预期样本数。
     *
     * @param state 已完成状态。
     * @return 完成时的样本总量。
     */
    private long expected(TaskRunVO state) {
        if (state.getCheckpoint() != null && state.getCheckpoint().get("total") instanceof Number total) {
            return total.longValue();
        }
        throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "完成的评测缺少样本计数");
    }

    /**
     * 限制审计链接为不含凭证的 HTTP(S) 地址。
     *
     * @param value 可选审计链接。
     */
    private void validatePipeline(String value) {
        if (value == null) {
            return;
        }
        try {
            var uri = URI.create(value);
            if (uri.getHost() != null && uri.getUserInfo() == null
                    && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                return;
            }
        } catch (IllegalArgumentException exception) {
            // 保留固定错误文案，不回显链接。
        }
        throw invalid("流水线审计链接需要有效的 HTTP(S) 地址");
    }

    /**
     * 校验有限非负容忍度。
     *
     * @param value 可选容忍度。
     * @return 是否可用。
     */
    private boolean validLimit(Double value) {
        return value == null || (Double.isFinite(value) && value >= 0);
    }

    /**
     * 生成适合日志和页面的稳定逐条摘要。
     *
     * @param result 规则结论。
     * @return 指标、规则和原因码。
     */
    private String reason(GateRuleResult result) {
        return result.getMetric() + " / " + result.getRuleId() + " / " + result.getReason();
    }

    /**
     * 参数无效。
     *
     * @param message 固定文案。
     * @return 参数错误。
     */
    private HubException invalid(String message) {
        return new HubException(ErrorCode.INVALID_ARGUMENT, message);
    }

    /**
     * 当前资源状态不允许执行。
     *
     * @param message 固定文案。
     * @return 冲突错误。
     */
    private static HubException conflict(String message) {
        return new HubException(ErrorCode.CONFLICT, message);
    }

    /**
     * 在审计快照中冻结实际基线，保留策略定义供下次解析。
     *
     * @param project 项目。
     * @param policy 原策略。
     * @param run 候选。
     * @return 本次执行快照。
     */
    GateConfigurationVO resolved(String project, GateConfigurationVO policy, EvalRunSnapshot run) {
        if (policy.getBaselineMode() != BaselineMode.LAST_PASSED_RELEASE) {
            return policy;
        }
        boolean performance = policy.getRules().stream().anyMatch(rule -> GateAnalytics.ENGINEERING.contains(rule.getMetric()));
        var last = gates.lastPassed(project, policy.getSuiteId(), run.getCreatedAt(), performance);
        var snapshot = new GateConfigurationVO(policy.getId(), policy.getName(), policy.getSuiteId(),
                last.map(Map.Entry::getKey).orElse(null), last.map(Map.Entry::getValue).orElse(null),
                policy.getBaselineMissingBehavior(), policy.getRules(), policy.isEnabled(), policy.getUpdatedAt());
        snapshot.setBaselineMode(policy.getBaselineMode());
        return snapshot;
    }
}
