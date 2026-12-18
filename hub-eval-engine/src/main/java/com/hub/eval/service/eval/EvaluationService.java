package com.hub.eval.service.eval;

import com.hub.core.enums.SutCapability;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.dto.eval.TemplatePreviewRequest;
import com.hub.core.model.DataSample;
import com.hub.core.bo.eval.TaskTemplateSnapshot;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.eval.EvalSuiteRequest;
import com.hub.core.dto.report.ReportTaskScopeRequest;
import com.hub.core.dto.sut.InferenceRunRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.PluginKind;
import com.hub.core.enums.TaskStatus;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.eval.EvalRunVO;
import com.hub.core.vo.eval.EvalSampleScoreVO;
import com.hub.core.vo.eval.EvalSuiteVO;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.eval.evaluator.benchmark.BenchmarkSamples;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.service.registry.RuntimePluginCatalog;
import com.hub.eval.service.sut.SutRegistryService;
import com.hub.eval.sut.SutFingerprint;
import com.hub.infra.security.AuthorizationProperties;
import com.hub.infra.security.ProjectAuthorizationFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 管理不可变套件并分发各被测版本的真实推理任务。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class EvaluationService {

    /** 控制面不会再次转换的推理状态。 */
    private static final Set<TaskStatus> CLOSED = Set.of(TaskStatus.SUCCEEDED, TaskStatus.FAILED, TaskStatus.CANCELLED);

    /** 评测持久化。 */
    private final EvaluationStore store;

    /** 受控控制面访问。 */
    private final ControlPlaneClient control;

    /** 评测服务的内部调用令牌。 */
    private final AuthorizationProperties authorization;

    /** 运行时评判器目录。 */
    private final RuntimePluginCatalog catalog;

    /** Benchmark 适配器。 */
    private final BenchmarkSamples benchmarks;

    /** 保留 D7 模型、凭证和快照校验。 */
    private final SutRegistryService suts;

    /**
     * 校验数据分区与评判器登记并冻结套件。
     *
     * @param project 项目。
     * @param body 套件配置。
     * @param http 请求上下文。
     * @return 冻结套件。
     */
    public EvalSuiteVO createSuite(String project, EvalSuiteRequest body, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        var snapshot = control.evaluationReference(authorization.getInternalToken(), http.getHeader("Cookie"),
                project, body.getDatasetId(), body.getDatasetVersionId(), Permission.EVAL_WRITE);
        var splits = snapshot.getSplits();
        boolean eval = splits.getOrDefault("EVAL", 0L) > 0;
        boolean gold = splits.getOrDefault("GOLD", 0L) > 0;
        if ((!eval && !gold) || splits.getOrDefault("TRAIN", 0L) > 0) {
            throw new HubException(ErrorCode.EVALUATION_SPLIT_INVALID,
                    "套件只接受非空 EVAL/GOLD 发布数据，不能包含 TRAIN 分区");
        }

        var config = new LinkedHashMap<>(body.getConfig() == null ? Map.of() : body.getConfig());
        try {
            config.put("benchmark", benchmarks.require(String.valueOf(config.getOrDefault("benchmark", "native"))));
        } catch (IllegalArgumentException exception) {
            throw invalid("不支持的 Benchmark 模板");
        }
        String templateId = body.getTaskTemplateId();
        String version = body.getTaskTemplateVersion();
        if ((templateId == null) != (version == null)) {
            throw invalid("模板与版本必须同时指定");
        }
        var frozen = template(project, templateId == null ? (String) config.get("benchmark") : templateId,
                version == null ? "1.0.0" : version, http);
        config.put("benchmark", frozen.getSource().startsWith("builtin/") ? frozen.getTemplateId() : "native");
        config.put("taskTemplate", store.templateFields(frozen));
        config.remove("requiredCapabilities");
        var required = new HashSet<>(frozen.getRequiredCapabilities());
        if (store.encode(config).length() > 65536 || new HashSet<>(body.getEvaluatorIds()).size() != body.getEvaluatorIds().size()) {
            throw invalid("套件配置过大或评判器重复");
        }
        var deployed = catalog.list().stream().filter(plugin -> plugin.getKind() == PluginKind.EVALUATOR).toList();
        var metrics = new ArrayList<EvalMetricBinding>();
        for (String reference : body.getEvaluatorIds()) {
            var versions = deployed.stream().filter(plugin -> reference.equals(plugin.getPluginId())).toList();
            PluginDescriptor descriptor;
            if (versions.size() == 1) {
                descriptor = versions.getFirst();
            } else {
                var registered = control.pluginReference(authorization.getInternalToken(), http.getHeader("Cookie"),
                        project, reference);
                descriptor = deployed.stream().filter(plugin -> registered.getKind() == PluginKind.EVALUATOR
                        && registered.getPluginId().equals(plugin.getPluginId())
                        && registered.getVersion().equals(plugin.getVersion())).findFirst()
                        .orElseThrow(() -> invalid("登记的评判器版本未部署"));
            }
            required.addAll(descriptor.getSutCapabilities());
            var parameters = metricParameters(config, reference, descriptor.getPluginId());
            metrics.add(new EvalMetricBinding(reference, descriptor.getPluginId(), descriptor.getVersion(), parameters));
        }
        if (metrics.stream().map(EvalMetricBinding::getId).distinct().count() != metrics.size()) {
            throw invalid("同一个运行时指标在套件中只能登记一次");
        }
        if (!required.isEmpty()) {
            if (body.getSutIds() != null && !body.getSutIds().isEmpty()) {
                suts.requireCapabilities(project, body.getSutIds(), required, http);
            } else if (catalog.list().stream().noneMatch(plugin -> plugin.getKind() == PluginKind.ADAPTER
                    && plugin.getSutCapabilities().containsAll(required))) {
                throw new HubException(ErrorCode.SUT_CAPABILITY_MISMATCH, "没有可满足全部推理能力的适配器");
            }
            config.put("requiredCapabilities", required.stream().map(Enum::name).sorted().toList());
        }
        body.setConfig(config);
        return store.createSuite(project, body, eval && gold ? "EVAL_GOLD" : eval ? "EVAL" : "GOLD", metrics);
    }

    /**
     * 分页读取当前项目套件。
     *
     * @param project 项目。
     * @param page 页码。
     * @param size 页大小。
     * @param query 搜索词。
     * @param http 请求上下文。
     * @return 项目分页。
     */
    public PageVO<EvalSuiteVO> suites(String project, int page, int size, String query, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        return new PageVO<>(store.suites(project, query, size, (long) (page - 1) * size),
                store.count(project, query, true), page, size);
    }

    /**
     * 按稳定标识读取项目内任意不可变套件。
     *
     * @param project 项目。
     * @param id 套件标识。
     * @param http 当前请求。
     * @return 已授权套件。
     */
    public EvalSuiteVO suite(String project, String id, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        return store.suite(project, id);
    }

    /**
     * 幂等提交套件内被测版本，一个真实控制面任务对应一个被测版本。
     *
     * @param project 项目。
     * @param key 客户端幂等键。
     * @param body 评测参数。
     * @param http 请求上下文。
     * @return 已关联的真实状态。
     */
    public EvalRunVO submit(String project, String key, EvalRunRequest body, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        if (body.getSourceEvaluationId() != null) {
            throw invalid("请通过重评接口指定预测来源");
        }
        return submitVerified(project, key, body, http);
    }

    /**
     * 统一校验普通任务与服务端构造的重评请求。
     *
     * @param project 项目。
     * @param key 幂等键。
     * @param body 任务配置。
     * @param http 请求。
     * @return 评测状态。
     */
    private EvalRunVO submitVerified(String project, String key, EvalRunRequest body, HttpServletRequest http) {
        if (key.isBlank() || key.length() > 128 || body.getSamplingRate() == null
                || new HashSet<>(body.getSutIds()).size() != body.getSutIds().size()) {
            throw invalid("评测幂等键、取样或被测版本不合法");
        }
        int percent = samplingPercent(body);
        if (body.getCommitSha() != null && percent != 100) {
            throw invalid("发布评测必须使用全量样本");
        }
        if (body.getCommitSha() != null) {
            // 分发前一次性检查所有版本，避免部分提交后才发现版本不匹配。
            for (String target : body.getSutIds()) {
                suts.requireReleaseVersion(project, target, body.getCommitSha(), http);
            }
        }
        var suite = verifiedSuite(project, body.getSuiteId(), http);
        if (suite.getConfig().get("requiredCapabilities") instanceof List<?> names && !names.isEmpty()) {
            var required = names.stream().map(name -> SutCapability.valueOf(name.toString())).collect(Collectors.toSet());
            suts.requireCapabilities(project, body.getSutIds(), required, http);
        }
        var run = store.reserve(project, (String) http.getAttribute("hub.subject"), key,
                body, SutFingerprint.hash(bodyMap(body)));
        return dispatch(project, run, suite, percent, http);
    }

    /**
     * 校验套件锁定的版本仍满足当前评测访问要求。
     *
     * @param project 项目。
     * @param suiteId 套件标识。
     * @param http 已授权请求。
     * @return 已校验数据版本的不可变套件。
     */
    private EvalSuiteVO verifiedSuite(String project, String suiteId, HttpServletRequest http) {
        var suite = store.suite(project, suiteId);
        control.evaluationReference(authorization.getInternalToken(), http.getHeader("Cookie"),
                project, suite.getDatasetId(), suite.getDatasetVersionId(), Permission.EVAL_WRITE);
        return suite;
    }

    /**
     * 将固定采样比例转为推理子任务支持的整百分点。
     *
     * @param body 评测请求。
     * @return 采样百分点。
     */
    private int samplingPercent(EvalRunRequest body) {
        try {
            return body.getSamplingRate().movePointRight(2).intValueExact();
        } catch (ArithmeticException exception) {
            throw invalid("取样率以整百分点配置");
        }
    }

    /**
     * 幂等分发尚未关联的被测版本，保留已提交的真实任务。
     *
     * @param project 项目。
     * @param run 已保存的固定评测运行。
     * @param suite 已通过预校验的评测套件。
     * @param percent 采样百分点。
     * @param http 已授权请求。
     * @return 当前父运行的真实状态。
     */
    private EvalRunVO dispatch(
            String project, EvalRunSnapshot run, EvalSuiteVO suite, int percent, HttpServletRequest http) {
        var body = run.getRequest();
        if (run.getChildren().size() == body.getSutIds().size()) {
            return readRun(project, run.getId(), http);
        }
        var token = UUID.randomUUID();
        if (!store.beginDispatch(project, run.getId(), token)) {
            return readRun(project, run.getId(), http);
        }
        try {
            var linked = store.run(project, run.getId()).getChildren();
            for (String target : body.getSutIds()) {
                if (linked.containsKey(target)) {
                    continue;
                }
                if (!store.renewDispatch(project, run.getId(), token)) {
                    throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "评测分发租约已过期，请重新读取任务");
                }
                var child = new InferenceRunRequest();
                child.setName(body.getName());
                child.setTargetId(target);
                child.setDatasetId(suite.getDatasetId());
                child.setDatasetVersionId(suite.getDatasetVersionId());
                child.setConcurrency(body.getConcurrency());
                child.setTokenBudget(body.getTokenBudget());
                child.setPerformanceMode(body.isPerformanceMode());
                child.setCommitSha(body.getCommitSha());
                child.setRepeatN(body.getRepeatN());
                // 远程请求结果不确定时，重放使用原子任务键并补齐本地关联。
                var accepted = suts.submitBound(project, childKey(run.getId(), target),
                        child, suite.getId(), run.getId(), percent, http);
                store.link(project, run.getId(), target, accepted.getId());
            }
        } catch (RuntimeException failure) {
            try {
                store.finishDispatch(project, run.getId(), token, true);
            } catch (RuntimeException observationFailure) {
                failure.addSuppressed(observationFailure);
            }
            throw failure;
        }
        store.finishDispatch(project, run.getId(), token, false);
        return readRun(project, run.getId(), http);
    }

    /**
     * 在父任务与被测版本的固定范围生成子任务键。
     *
     * @param parent 父任务。
     * @param target 被测版本。
     * @return 重试和恢复共用的幂等键。
     */
    static String childKey(String parent, String target) {
        return parent + ":" + SutFingerprint.hash(target);
    }

    /**
     * 查询聚合后的实际推理进度。
     *
     * @param project 项目。
     * @param id 评测标识。
     * @param http 请求上下文。
     * @return 真实进度。
     */
    public EvalRunVO run(String project, String id, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        return readRun(project, id, http);
    }

    /**
     * 查询当前评测已经持久化的样本评分。
     *
     * @param project 项目。
     * @param id 评测标识。
     * @param page 页码。
     * @param size 页大小。
     * @param http 已验证请求。
     * @return 评分分页。
     */
    public PageVO<EvalSampleScoreVO> scores(String project, String id, int page, int size, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        store.run(project, id);
        return store.scores(project, id, page, size);
    }

    /**
     * 查询当前项目评测任务列表。
     *
     * @param project 项目。
     * @param page 页码。
     * @param size 页大小。
     * @param query 搜索词。
     * @param status 可选的父级状态过滤。
     * @param http 请求上下文。
     * @return 项目分页。
     */
    public PageVO<EvalRunVO> runs(
            String project, int page, int size, String query, TaskStatus status, HttpServletRequest http) {
        return runs(project, page, size, query, status, null, null, http);
    }

    /**
     * 先用持久化状态和资源标识过滤，再按页批量读取子任务进度。
     *
     * @param project 项目。
     * @param page 页码。
     * @param size 页大小。
     * @param query 搜索词。
     * @param status 可选状态，使用最近的后台观测。
     * @param suiteId 可选的精确套件标识。
     * @param sutId 可选的精确被测版本标识。
     * @param http 当前请求。
     * @return 评测任务与总数。
     */
    public PageVO<EvalRunVO> runs(String project, int page, int size, String query, TaskStatus status,
            String suiteId, String sutId, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        if (status == null && suiteId == null && sutId == null) {
            var runs = store.runs(project, query, size, (page - 1L) * size);
            return new PageVO<>(views(project, runs, http), store.count(project, query, false), page, size);
        }
        var matched = status == TaskStatus.SUCCEEDED && suiteId == null && sutId == null
                ? store.succeeded(project, query, page, size)
                : store.runsPage(project, query, status, suiteId, sutId, page, size);
        var rows = views(project, matched.getItems(), http);
        if (status != null) {
            // 页内采用筛选所用的投影版本；详情仍返回实时状态。
            rows.forEach(row -> row.setStatus(status));
        }
        return new PageVO<>(rows, matched.getTotal(), page, size);
    }

    /**
     * 对可转换的子任务执行幂等取消或恢复。
     *
     * @param project 项目。
     * @param id 父任务。
     * @param action 控制命令。
     * @param http 请求上下文。
     * @return 最新进度。
     */
    public EvalRunVO command(String project, String id, String action, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        var run = store.run(project, id);
        if (EvaluationStore.CANCELLED_SUBMISSION.equals(run.getSubmissionError())) {
            return views(project, List.of(run), http).getFirst();
        }
        if ("cancel".equals(action) && incomplete(run)) {
            return cancelIncomplete(project, run, http);
        }
        if ("resume".equals(action) && run.getSubmissionError() != null
                && run.getChildren().size() < run.getRequest().getSutIds().size()) {
            // 子任务的幂等键按提交者隔离，恢复必须保留原提交身份。
            if (!store.submittedBy(project, id, (String) http.getAttribute("hub.subject"))) {
                throw new HubException(ErrorCode.FORBIDDEN, "请由原评测提交者重新分发缺失的推理任务");
            }
            var body = run.getRequest();
            return dispatch(project, run, verifiedSuite(project, body.getSuiteId(), http), samplingPercent(body), http);
        }
        String cookie = http.getHeader("Cookie");
        for (String child : run.getChildren().values()) {
            var status = control.taskState(cookie, project, child).getStatus();
            if ((action.equals("cancel") && !CLOSED.contains(status))
                    || (action.equals("resume") && status == TaskStatus.PAUSED)) {
                control.taskCommand(cookie, http.getHeader("X-XSRF-TOKEN"), project, child, action);
            }
        }
        store.scheduleReconciliation(project, id);
        return views(project, List.of(run), http).getFirst();
    }

    /**
     * 串行取消已接收的推理任务，并禁止继续分发其余被测版本。
     *
     * @param project 已授权项目。
     * @param run 部分分发失败的评测快照。
     * @param http 当前操作者会话。
     * @return 已重读的取消状态。
     */
    private EvalRunVO cancelIncomplete(String project, EvalRunSnapshot run, HttpServletRequest http) {
        String id = run.getId();
        var token = UUID.randomUUID();
        if (!store.beginDispatch(project, id, token)) {
            throw new HubException(ErrorCode.CONFLICT, "评测正在分发或取消，请稍后重试");
        }
        try {
            var observations = control.evaluationChildren(authorization.getInternalToken(), project,
                    new ReportTaskScopeRequest(List.of(id)));
            var accepted = EvaluationReconciler.matchingChildren(store.submitter(project, id), run, observations);
            accepted.values().forEach(child -> store.link(project, id, child.getTargetId(), child.getId()));
            String cookie = http.getHeader("Cookie");
            for (var child : store.run(project, id).getChildren().values()) {
                if (!store.renewDispatch(project, id, token)) {
                    throw new HubException(ErrorCode.CONFLICT, "取消租约已过期，请重试");
                }
                if (!CLOSED.contains(control.taskState(cookie, project, child).getStatus())) {
                    control.taskCommand(cookie, http.getHeader("X-XSRF-TOKEN"), project, child, "cancel");
                }
            }
            store.finishCancelledDispatch(project, id, token);
        } catch (RuntimeException failure) {
            try {
                store.finishDispatch(project, id, token, true);
            } catch (RuntimeException releaseFailure) {
                failure.addSuppressed(releaseFailure);
            }
            throw failure;
        }
        return readRun(project, id, http);
    }

    /**
     * 判断父任务是否还缺少已持久化的子任务关联。
     *
     * @param run 固定快照。
     * @return 是否为部分分发失败。
     */
    private boolean incomplete(EvalRunSnapshot run) {
        return run.getSubmissionError() != null && run.getChildren().size() < run.getRequest().getSutIds().size();
    }

    /**
     * 读取单次父级运行并复用批量聚合。
     *
     * @param project 项目。
     * @param id 父运行。
     * @param http 已鉴权请求。
     * @return 真实状态的评测视图。
     */
    private EvalRunVO readRun(String project, String id, HttpServletRequest http) {
        var result = views(project, List.of(store.run(project, id)), http).getFirst();
        if (result.getStatus() == TaskStatus.SUCCEEDED) {
            store.markSucceeded(project, id);
        }
        return result;
    }

    /**
     * 使用原会话批量读取指定父运行对应的推理状态。
     *
     * @param project 已授权项目。
     * @param runs 父运行快照。
     * @param http 当前已鉴权请求。
     * @return 顺序与父运行快照一致的真实状态。
     */
    private List<EvalRunVO> views(String project, List<EvalRunSnapshot> runs, HttpServletRequest http) {
        var ids = runs.stream().flatMap(run -> run.getChildren().values().stream()).distinct().toList();
        var states = new LinkedHashMap<String, TaskRunVO>();
        for (int start = 0; start < ids.size(); start += ReportTaskScopeRequest.MAX_TASK_IDS) {
            var batch = ids.subList(start, Math.min(ids.size(), start + ReportTaskScopeRequest.MAX_TASK_IDS));
            var observations = control.inferenceStates(authorization.getInternalToken(), http.getHeader("Cookie"),
                    project, new ReportTaskScopeRequest(batch));
            observations.forEach(task -> states.put(task.getId(), task));
        }
        if (!states.keySet().containsAll(ids)) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "评测子任务状态暂不可用");
        }
        return runs.stream().map(run -> view(run, states)).toList();
    }

    /**
     * 汇总固定父运行及已读取的真实子任务观测。
     *
     * @param run 父运行。
     * @param observations 已按 ID 加载的子任务。
     * @return 父运行状态与进度。
     */
    private EvalRunVO view(EvalRunSnapshot run, Map<String, TaskRunVO> observations) {
        var body = run.getRequest();
        var children = body.getSutIds().stream().map(run.getChildren()::get)
                .filter(Objects::nonNull).map(observations::get).toList();
        var states = children.stream().map(TaskRunVO::getStatus).collect(Collectors.toSet());
        boolean cancelled = EvaluationStore.CANCELLED_SUBMISSION.equals(run.getSubmissionError());
        boolean incomplete = !cancelled && incomplete(run);
        var status = aggregateStatus(states, children.size() == body.getSutIds().size(), incomplete, cancelled);
        return EvalRunVO.builder().id(run.getId()).name(body.getName()).suiteId(body.getSuiteId())
                .sutIds(body.getSutIds()).status(status).createdAt(run.getCreatedAt())
                .commitSha(body.getCommitSha()).performanceMode(body.isPerformanceMode())
                .tokenBudget(body.getTokenBudget()).actualTokens(children.stream().mapToLong(TaskRunVO::getTokens).sum())
                .overageTokens(metricTotal(children, "overageTokens"))
                .progress(children.stream().mapToInt(TaskRunVO::getProgress).sum() / body.getSutIds().size())
                .completedSamples(metricTotal(children, "completed")).totalSamples(metricTotal(children, "total"))
                .cancellable(!cancelled && (incomplete || states.stream().anyMatch(state -> !CLOSED.contains(state))))
                .childStatuses(run.getChildren().entrySet().stream().collect(Collectors.toMap(
                        Map.Entry::getKey, entry -> observations.get(entry.getValue()).getStatus())))
                .error(incomplete ? run.getSubmissionError()
                        : children.stream().map(TaskRunVO::getError).filter(Objects::nonNull).findFirst().orElse(null))
                .updatedAt(children.stream().map(TaskRunVO::getUpdatedAt).filter(Objects::nonNull)
                        .max(OffsetDateTime::compareTo).orElse(run.getCreatedAt()))
                .repeatN(body.getRepeatN()).build();
    }

    /**
     * 详情和后台索引沿用同一组父状态规则。
     *
     * @param states 已观测子任务状态。
     * @param complete 是否已观测全部预期版本。
     * @param incomplete 已确认本次分发缺少子任务。
     * @param cancelled 部分分发已经取消。
     * @return 权威观测对应的父状态。
     */
    static TaskStatus aggregateStatus(Set<TaskStatus> states, boolean complete, boolean incomplete, boolean cancelled) {
        if (cancelled) {
            return states.stream().allMatch(CLOSED::contains) ? TaskStatus.CANCELLED : TaskStatus.RUNNING;
        }
        if (incomplete) {
            return TaskStatus.FAILED;
        }
        if (states.contains(TaskStatus.RUNNING)) {
            return TaskStatus.RUNNING;
        }
        if (!complete || states.contains(TaskStatus.QUEUED)) {
            return TaskStatus.QUEUED;
        }
        if (states.contains(TaskStatus.PENDING)) {
            return TaskStatus.PENDING;
        }
        if (states.contains(TaskStatus.PAUSED)) {
            return TaskStatus.PAUSED;
        }
        if (states.contains(TaskStatus.FAILED)) {
            return TaskStatus.FAILED;
        }
        return states.contains(TaskStatus.CANCELLED) ? TaskStatus.CANCELLED : TaskStatus.SUCCEEDED;
    }

    /**
     * 从控制面断点读取实际统计。
     *
     * @param children 子任务。
     * @param name 指标名称。
     * @return 聚合总值。
     */
    private long metricTotal(List<TaskRunVO> children, String name) {
        return children.stream().map(TaskRunVO::getCheckpoint).filter(Objects::nonNull)
                .map(value -> value.getOrDefault(name, 0)).filter(Number.class::isInstance)
                .mapToLong(value -> ((Number) value).longValue()).sum();
    }

    /**
     * 读取以登记或运行时标识绑定的参数。
     *
     * @param config 已冻结配置。
     * @param reference 项目登记。
     * @param id 运行时标识。
     * @return 此评判器参数。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> metricParameters(Map<String, Object> config, String reference, String id) {
        if (!(config.get("metrics") instanceof Map<?, ?> metrics)) {
            return Map.of();
        }
        Object value = metrics.containsKey(reference) ? metrics.get(reference) : metrics.get(id);
        if (value == null) {
            return Map.of();
        }
        if (value instanceof Map<?, ?> parameters) {
            return (Map<String, Object>) parameters;
        }
        throw invalid("指标参数必须是 JSON 对象");
    }

    /**
     * 对完整评测参数计算幂等请求摘要。
     *
     * @param body 已验证请求。
     * @return 规范化 JSON。
     */
    private Map<String, Object> bodyMap(EvalRunRequest body) {
        var fields = new LinkedHashMap<String, Object>();
        if (body.getSourceEvaluationId() != null) {
            fields.put("sourceEvaluationId", body.getSourceEvaluationId());
        }
        if (body.getRepeatN() != null && body.getRepeatN() > 1) {
            fields.put("repeatN", body.getRepeatN());
        }
        if (body.getCommitSha() != null) {
            fields.put("commitSha", body.getCommitSha());
        }
        if (body.isPerformanceMode()) {
            fields.put("performanceMode", true);
        }
        fields.putAll(Map.of("name", body.getName(), "suite", body.getSuiteId(), "targets", body.getSutIds(),
                "concurrency", body.getConcurrency(), "samplingRate", body.getSamplingRate().stripTrailingZeros(),
                "tokenBudget", body.getTokenBudget()));
        return fields;
    }

    /**
     * 生成固定评测参数错误。
     *
     * @param message 安全文案。
     * @return 领域异常。
     */
    private HubException invalid(String message) {
        return new HubException(ErrorCode.INVALID_ARGUMENT, message);
    }

    /**
     * 校验控制面返回的已发布模板身份。
     *
     * @param project 项目。
     * @param id 模板标识。
     * @param version 模板版本。
     * @param http 请求。
     * @return 完整快照。
     */
    private TaskTemplateSnapshot template(String project, String id, String version, HttpServletRequest http) {
        var frozen = control.taskTemplate(authorization.getInternalToken(), http.getHeader("Cookie"), project, id, version);
        if (frozen == null || !id.equals(frozen.getTemplateId()) || !version.equals(frozen.getVersion())) {
            throw invalid("模板版本不可用");
        }
        return frozen;
    }

    /**
     * 只返回用户提供的样本实际发送给适配器的字段。
     *
     * @param project 项目。
     * @param body 预览参数。
     * @param http 请求。
     * @return 投影。
     */
    public Map<String, Object> preview(String project, TemplatePreviewRequest body, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        var frozen = template(project, body.getTaskTemplateId(), body.getTaskTemplateVersion(), http);
        try {
            var sample = new DataSample("preview", Modality.TEXT, DataSplit.EVAL, List.of("preview"), List.of(),
                    body.getPayload());
            return benchmarks.project(benchmarks.render(sample, frozen), frozen).getPayload();
        } catch (IllegalArgumentException failure) {
            throw invalid("预览样本不符合模板要求");
        }
    }

    /**
     * 重新评分，复制原任务选样参数，冻结来源且禁用性能模式。
     *
     * @param project 项目。
     * @param id 来源父任务。
     * @param key 幂等键。
     * @param suiteId 目标套件。
     * @param http 请求。
     * @return 新任务。
     */
    public EvalRunVO reEvaluate(String project, String id, String key, String suiteId, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.EVAL_WRITE);
        var view = readRun(project, id, http);
        var source = store.run(project, id);
        var original = source.getRequest();
        var oldSuite = store.suite(project, original.getSuiteId());
        var next = verifiedSuite(project, suiteId, http);
        if (!oldSuite.getDatasetId().equals(next.getDatasetId())
                || !oldSuite.getDatasetVersionId().equals(next.getDatasetVersionId())
                || !oldSuite.getConfig().getOrDefault("benchmark", "native")
                    .equals(next.getConfig().getOrDefault("benchmark", "native"))) {
            throw invalid("重评必须使用相同数据版本和推理输入");
        }
        var oldTemplate = store.template(oldSuite.getConfig());
        var newTemplate = store.template(next.getConfig());
        if (!Objects.equals(oldTemplate, newTemplate)
                && ((oldTemplate != null && !oldTemplate.getSource().startsWith("builtin/"))
                || (newTemplate != null && !newTemplate.getSource().startsWith("builtin/")))) {
            throw invalid("重评不能变更推理模板");
        }
        if (view.getStatus() != TaskStatus.SUCCEEDED || view.getTotalSamples() <= 0
                || !source.getChildren().keySet().equals(Set.copyOf(original.getSutIds()))
                || source.getChildren().values().stream().mapToLong(child -> store.predictions(project, child)).sum()
                    != view.getTotalSamples()) {
            throw invalid("来源任务未完成或预测快照缺失");
        }
        var body = new EvalRunRequest();
        body.setSourceEvaluationId(id);
        body.setName("重评 " + id);
        body.setSuiteId(suiteId);
        body.setSamplingRate(original.getSamplingRate());
        body.setConcurrency(original.getConcurrency());
        body.setSutIds(original.getSutIds());
        body.setTokenBudget(original.getTokenBudget());
        body.setCommitSha(original.getCommitSha());
        return submitVerified(project, key, body, http);
    }
}
