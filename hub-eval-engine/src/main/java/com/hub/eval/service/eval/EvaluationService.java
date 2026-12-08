package com.hub.eval.service.eval;

import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.eval.EvalSuiteRequest;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 管理不可变套件并分发各被测版本的真实推理任务。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class EvaluationService {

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
            throw invalid("套件只接受非空 EVAL/GOLD 发布数据");
        }

        var config = new LinkedHashMap<>(body.getConfig() == null ? Map.of() : body.getConfig());
        try {
            config.put("benchmark", benchmarks.require(String.valueOf(config.getOrDefault("benchmark", "native"))));
        } catch (IllegalArgumentException exception) {
            throw invalid("不支持的 Benchmark 模板");
        }
        if (store.encode(config).length() > 65536 || new HashSet<>(body.getEvaluatorIds()).size() != body.getEvaluatorIds().size()) {
            throw invalid("套件配置过大或评判器重复");
        }
        var deployed = catalog.list().stream().filter(plugin -> plugin.getKind() == PluginKind.EVALUATOR).toList();
        var metrics = new ArrayList<EvalMetricBinding>();
        for (String reference : body.getEvaluatorIds()) {
            var versions = deployed.stream().filter(plugin -> reference.equals(plugin.getPluginId())).toList();
            com.hub.core.contract.registry.PluginDescriptor descriptor;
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
            var parameters = metricParameters(config, reference, descriptor.getPluginId());
            metrics.add(new EvalMetricBinding(reference, descriptor.getPluginId(), descriptor.getVersion(), parameters));
        }
        if (metrics.stream().map(EvalMetricBinding::getId).distinct().count() != metrics.size()) {
            throw invalid("同一个运行时指标在套件中只能登记一次");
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
        if (key.isBlank() || key.length() > 128 || body.getSamplingRate() == null
                || new HashSet<>(body.getSutIds()).size() != body.getSutIds().size()) {
            throw invalid("评测幂等键、取样或被测版本不合法");
        }
        int percent;
        try {
            percent = body.getSamplingRate().movePointRight(2).intValueExact();
        } catch (ArithmeticException exception) {
            throw invalid("取样率以整百分点配置");
        }
        var suite = store.suite(project, body.getSuiteId());
        var run = store.reserve(project, (String) http.getAttribute("hub.subject"), key, body, SutFingerprint.hash(bodyMap(body)));
        for (String target : body.getSutIds()) {
            if (run.getChildren().containsKey(target)) {
                continue;
            }
            var child = new InferenceRunRequest();
            child.setName(body.getName());
            child.setTargetId(target);
            child.setDatasetId(suite.getDatasetId());
            child.setDatasetVersionId(suite.getDatasetVersionId());
            child.setConcurrency(body.getConcurrency());
            child.setTokenBudget(body.getTokenBudget());
            var accepted = suts.submitBound(project, run.getId() + ":" + SutFingerprint.hash(target),
                    child, suite.getId(), run.getId(), percent, http);
            store.link(project, run.getId(), target, accepted.getId());
        }
        return view(project, store.run(project, run.getId()), http);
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
        return view(project, store.run(project, id), http);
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
     * @param http 请求上下文。
     * @return 项目分页。
     */
    public PageVO<EvalRunVO> runs(String project, int page, int size, String query, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        var runs = store.runs(project, query, size, (long) (page - 1) * size).stream()
                .map(id -> view(project, store.run(project, id), http)).toList();
        return new PageVO<>(runs, store.count(project, query, false), page, size);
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
        var terminal = Set.of(TaskStatus.SUCCEEDED, TaskStatus.FAILED, TaskStatus.CANCELLED);
        String cookie = http.getHeader("Cookie");
        for (String child : run.getChildren().values()) {
            var status = control.taskState(cookie, project, child).getStatus();
            if ((action.equals("cancel") && !terminal.contains(status))
                    || (action.equals("resume") && status == TaskStatus.PAUSED)) {
                control.taskCommand(cookie, http.getHeader("X-XSRF-TOKEN"), project, child, action);
            }
        }
        return view(project, run, http);
    }

    /**
     * 将持久化子任务状态汇总。
     *
     * @param project 项目。
     * @param run 父任务快照。
     * @param http 已鉴权请求。
     * @return 真实状态的评测视图。
     */
    private EvalRunVO view(String project, EvalRunSnapshot run, HttpServletRequest http) {
        var body = run.getRequest();
        var children = run.getChildren().values().stream()
                .map(id -> control.taskState(http.getHeader("Cookie"), project, id)).toList();
        var states = children.stream().map(TaskRunVO::getStatus).collect(java.util.stream.Collectors.toSet());
        var status = states.contains(TaskStatus.RUNNING) ? TaskStatus.RUNNING : TaskStatus.QUEUED;
        if (children.size() == body.getSutIds().size() && !states.contains(TaskStatus.QUEUED)
                && !states.contains(TaskStatus.PENDING) && !states.contains(TaskStatus.RUNNING)) {
            if (states.contains(TaskStatus.PAUSED)) {
                status = TaskStatus.PAUSED;
            } else if (states.contains(TaskStatus.FAILED)) {
                status = TaskStatus.FAILED;
            } else if (states.contains(TaskStatus.CANCELLED)) {
                status = TaskStatus.CANCELLED;
            } else {
                status = TaskStatus.SUCCEEDED;
            }
        }
        return EvalRunVO.builder().id(run.getId()).name(body.getName()).suiteId(body.getSuiteId())
                .sutIds(body.getSutIds()).status(status).createdAt(run.getCreatedAt())
                .progress(children.stream().mapToInt(TaskRunVO::getProgress).sum() / body.getSutIds().size())
                .completedSamples(metricTotal(children, "completed")).totalSamples(metricTotal(children, "total"))
                .error(children.stream().map(TaskRunVO::getError).filter(java.util.Objects::nonNull).findFirst().orElse(null))
                .updatedAt(children.stream().map(TaskRunVO::getUpdatedAt).filter(java.util.Objects::nonNull)
                        .max(java.time.OffsetDateTime::compareTo).orElse(run.getCreatedAt())).build();
    }

    /**
     * 从控制面断点读取实际统计。
     *
     * @param children 子任务。
     * @param name 指标名称。
     * @return 聚合总值。
     */
    private long metricTotal(List<TaskRunVO> children, String name) {
        return children.stream().map(TaskRunVO::getCheckpoint).filter(java.util.Objects::nonNull)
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
        return Map.of("name", body.getName(), "suite", body.getSuiteId(), "targets", body.getSutIds(),
                "concurrency", body.getConcurrency(), "samplingRate", body.getSamplingRate().stripTrailingZeros(),
                "tokenBudget", body.getTokenBudget());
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
}
