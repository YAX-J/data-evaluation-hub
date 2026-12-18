package com.hub.eval.report;

import com.hub.core.vo.report.TrendPointVO;
import com.hub.core.vo.report.SliceMetricVO;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.report.EvalFeedbackTransfer;
import com.hub.core.dto.report.FeedbackLookupRequest;
import com.hub.core.dto.report.EvalSourceSamplesRequest;
import com.hub.core.dto.report.FeedbackSelectionRequest;
import com.hub.core.dto.report.ReportTaskScopeRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.enums.TaskStatus;
import com.hub.core.vo.task.TaskRunVO;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import com.hub.core.vo.report.FeedbackProgressVO;
import com.hub.core.vo.report.BadcaseClusterVO;
import com.hub.core.vo.report.BadcaseVO;
import com.hub.core.vo.report.EvalReportVO;
import com.hub.core.vo.report.LeaderboardEntryVO;
import com.hub.core.vo.report.RegressionDiffVO;
import com.hub.core.vo.report.RegressionSampleVO;
import com.hub.core.vo.report.ReportMetricVO;
import com.hub.core.vo.report.ReportMetricValueVO;
import com.hub.core.vo.report.ReportUsageVO;
import com.hub.core.vo.sut.SutRegistrationVO;
import com.hub.eval.analytics.ReportQueries;
import com.hub.eval.mapper.report.ReportScopeStore;
import com.hub.eval.mapper.sut.EvaluationStore;
import com.hub.eval.mapper.sut.SutRegistryMapper;
import com.hub.eval.sut.SutFingerprint;
import com.hub.infra.security.AuthorizationProperties;
import com.hub.infra.security.ProjectAuthorizationFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 项目内真实评测的报告、同口径比较、排行和难例回流。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class ReportService {

    /** 低分难例分界。 */
    private static final double BADCASE_THRESHOLD = 0.6;

    /** ClickHouse DateTime64 UTC 文本格式。 */
    private static final DateTimeFormatter ANALYTICS_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSS");

    /** D8 固定套件、评测及子任务。 */
    private final EvaluationStore evaluations;

    /** D7 版本登记。 */
    private final SutRegistryMapper suts;

    /** 本地范围与回流版本引用。 */
    private final ReportScopeStore scopes;

    /** 已启用的 ClickHouse 查询。 */
    private final ObjectProvider<ReportQueries> repositories;

    /** 授权读取真实数据和完成状态。 */
    private final ControlPlaneClient control;

    /** 服务令牌。 */
    private final AuthorizationProperties authorization;

    /** 分析预测显示 JSON。 */
    private final ObjectMapper json;

    /** 用量的部署币种。 */
    private final ReportPricing.Properties pricing;

    /**
     * 计算当前实际报告。
     *
     * @param project 项目。
     * @param task 聚合任务。
     * @param http 已授权请求。
     * @return 真实多维报告。
     */
    public EvalReportVO report(String project, String task, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        var run = evaluations.run(project, task);
        var names = targets(project, run.getRequest().getSutIds());
        var taskIds = List.copyOf(run.getChildren().values());
        if (taskIds.isEmpty()) {
            return new EvalReportVO(task, run.getRequest().getName(), OffsetDateTime.now(ZoneOffset.UTC),
                    List.of(), new ReportUsageVO(null, null, null, null, pricing.getCurrency()));
        }
        var engineering = queries().engineering(project, taskIds);
        var metrics = new ArrayList<ReportMetricVO>();
        metric(metrics, engineering, names, "ttft", "首 Token 延迟", "ms");
        metric(metrics, engineering, names, "tpot", "后续 Token 平均延迟", "ms");
        metric(metrics, engineering, names, "p95", "P95 延迟", "ms");
        metric(metrics, engineering, names, "p99", "P99 延迟", "ms");
        var currency = currency(engineering);
        var average = new ArrayList<ReportMetricValueVO>();
        for (var row : engineering) {
            long count = row.path("predictions").asLong();
            BigDecimal cost = decimal(row, "total_cost");
            if (count > 0 && cost != null && currency.equals(row.path("currency").asText())) {
                average.add(metricValue(row, names, cost.divide(BigDecimal.valueOf(count), MathContext.DECIMAL64).doubleValue(),
                        null, null));
            }
        }
        if (!average.isEmpty()) {
            metrics.add(new ReportMetricVO("cost_per_prediction", "每样本观察成本", currency, false, average));
        }

        var scoreMetrics = new LinkedHashMap<String, List<ReportMetricValueVO>>();
        for (var row : queries().metrics(project, taskIds)) {
            String metric = row.path("metric").asText();
            double value = row.path("value").asDouble();
            var interval = StatisticalTests.interval(row, task + metric + row.path("target_id").asText());
            scoreMetrics.computeIfAbsent(metric, ignored -> new ArrayList<>())
                    .add(metricValue(row, names, value, interval[0], interval[1]));
        }
        scoreMetrics.forEach((key, values) -> metrics.add(new ReportMetricVO(key, key, "", true, values)));
        long observations = engineering.stream().mapToLong(row -> row.path("cached_observations").asLong()).sum();
        long hit = engineering.stream().mapToLong(row -> row.path("hits").asLong()).sum();
        BigDecimal cost = totalCost(engineering, currency);
        var usage = new ReportUsageVO(tokens(engineering, "input_tokens"), tokens(engineering, "output_tokens"),
                observations == 0 ? null : (double) hit / observations, cost, currency);
        return new EvalReportVO(task, run.getRequest().getName(), OffsetDateTime.now(ZoneOffset.UTC), metrics, usage);
    }

    /**
     * 先校验项目和真实子任务终态，再把完整明细写入下载流。
     *
     * @param project 项目。
     * @param task 父评测。
     * @param sutId 可选的被测版本。
     * @param http 当前用户请求。
     * @return 已授权的下载流。
     */
    public StreamingResponseBody exportDetails(String project, String task, String sutId, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        var run = evaluations.run(project, task);
        var targets = sutId == null ? run.getRequest().getSutIds() : List.of(choose(run, sutId));
        var children = targets.stream().map(run.getChildren()::get).filter(Objects::nonNull).toList();
        if (children.isEmpty() || children.size() != targets.size()
                || completed(project, children, http).size() != children.size()) {
            throw new HubException(ErrorCode.CONFLICT, "请等待请求范围内的被测版本成功完成");
        }
        var reportQueries = queries();
        return output -> reportQueries.exportDetails(project, children, output);
    }

    /**
     * 仅在同一不可变套件和共同评分指标下对齐完成的评测结果。
     *
     * @param project 项目。
     * @param task 候选任务。
     * @param baselineId 基线任务。
     * @param baselineSut 可选基线版本。
     * @param candidateSut 可选候选版本。
     * @param metric 可选稳定指标。
     * @param page 明细页码。
     * @param size 页大小。
     * @param http 已授权请求。
     * @return 摘要与明细。
     */
    public RegressionDiffVO compare(
            String project, String task, String baselineId, String baselineSut, String candidateSut,
            String metric, int page, int size, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        var candidate = evaluations.run(project, task);
        var baseline = evaluations.run(project, baselineId);
        if (task.equals(baselineId) || !candidate.getRequest().getSuiteId().equals(baseline.getRequest().getSuiteId())) {
            throw invalid("请选择同一套件中的不同评测任务");
        }
        String baseTarget = choose(baseline, baselineSut);
        String newTarget = choose(candidate, candidateSut);
        var baseId = baseline.getChildren().get(baseTarget);
        var newId = candidate.getChildren().get(newTarget);
        if (baseId == null || newId == null || completed(project, List.of(baseId, newId), http).size() != 2) {
            throw new HubException(ErrorCode.CONFLICT, "两个被测版本的推理任务均须成功完成");
        }
        var keys = bindings(project, candidate.getRequest().getSuiteId());
        var params = params(project, List.of(baseId, newId), page, size);
        List<JsonNode> values = queries().metrics(project, List.of(baseId, newId));
        var baseMetrics = values.stream().filter(row -> baseId.equals(row.path("eval_task_id").asText()))
                .map(row -> row.path("metric").asText()).collect(Collectors.toSet());
        var newMetrics = values.stream().filter(row -> newId.equals(row.path("eval_task_id").asText()))
                .map(row -> row.path("metric").asText()).collect(Collectors.toSet());
        String selected = metric;
        if (selected == null || selected.isBlank()) {
            selected = keys.stream().filter(baseMetrics::contains).filter(newMetrics::contains)
                    .findFirst().orElseGet(() -> keys.stream().findFirst().orElseThrow(
                            () -> invalid("套件没有可比较的评分指标")));
        }
        if (!keys.contains(selected)) {
            throw invalid("评分指标不属于该套件");
        }
        params.put("metric", selected);
        params.put("baseline", baseId);
        params.put("candidate", newId);
        var counts = queries().diffCounts(params);
        long up = counts.path("improved").asLong();
        long same = counts.path("unchanged").asLong();
        long down = counts.path("regressed").asLong();
        var items = queries().diffPage(params).stream().map(row -> new RegressionSampleVO(
                row.path("sample_id").asText(), brief(row.path("baseline_prediction").asText()),
                brief(row.path("candidate_prediction").asText()), row.path("baseline_score").asDouble(),
                row.path("candidate_score").asDouble(), row.path("delta").asDouble())).toList();
        var diff = new RegressionDiffVO(up, same, down, counts.path("baseline_only").asLong(),
                counts.path("candidate_only").asLong(), counts.path("unscored").asLong(), page, size,
                up + same + down, selected, baseTarget, newTarget, items);
        var test = StatisticalTests.paired(counts, baseId + newId + selected);
        diff.setTestMethod(test.getTestMethod());
        diff.setPValue(test.getPValue());
        diff.setStatisticallySignificant(test.getPValue() == null ? null : test.getPValue() < 0.05);
        return diff;
    }

    /**
     * 对指定套件已完成被测版本计算真实排行。
     *
     * @param project 项目。
     * @param suiteId 同一套件。
     * @param order 排行指标。
     * @param samplingPercent 抽样百分比，100 为正式榜。
     * @param search 名称或版本搜索。
     * @param page 页码。
     * @param size 页大小。
     * @param http 已授权请求。
     * @return 当前范围内的单套件排行。
     */
    public PageVO<LeaderboardEntryVO> leaderboard(
            String project, String suiteId, String order, int samplingPercent, String search,
            int page, int size, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        if (samplingPercent < 1 || samplingPercent > 100) {
            throw invalid("抽样百分比必须为 1 至 100");
        }
        if (suiteId == null || suiteId.isBlank()) {
            return new PageVO<>(List.of(), 0, page, size);
        }
        if (!Set.of("score", "efficiency").contains(order)) {
            throw invalid("排行排序不合法");
        }
        var suite = evaluations.suite(project, suiteId);
        var metrics = bindings(project, suiteId);
        var children = scopes.children(project, suiteId, samplingPercent, search);
        if (children.isEmpty() || metrics.isEmpty()) {
            return new PageVO<>(List.of(), 0, page, size);
        }
        var states = control.inferenceStates(authorization.getInternalToken(), http.getHeader("Cookie"),
                project, new ReportTaskScopeRequest(List.copyOf(children.keySet())));
        var completed = states.stream().filter(state -> state.getStatus() == TaskStatus.SUCCEEDED
                && children.containsKey(state.getId()) && state.getCheckpoint() != null
                && state.getCheckpoint().get("total") instanceof Number count && count.longValue() > 0).toList();
        if (completed.isEmpty()) {
            return new PageVO<>(List.of(), 0, page, size);
        }
        // 相同不可变套件、相同抽样比例必须有相同的预期样本量。
        var counts = completed.stream().map(state -> ((Number) state.getCheckpoint().get("total")).longValue())
                .distinct().toList();
        if (counts.size() != 1) {
            throw new HubException(ErrorCode.CONFLICT, "套件抽样数量不一致，无法比较");
        }
        var ids = completed.stream().map(TaskRunVO::getId).toList();
        var params = params(project, ids, page, size);
        params.put("metrics", String.join(",", metrics));
        params.put("expected", counts.getFirst().toString());
        params.put("order", order);
        params.put("currency", pricing.getCurrency());
        var rows = queries().leaderboard(params);
        long total = rows.isEmpty() && page == 1 ? 0
                : rows.isEmpty() ? queries().leaderboardCount(params) : rows.getFirst().path("total").asLong();
        var displays = targets(project, rows.stream().map(row -> row.path("target_id").asText()).distinct().toList());
        var items = rows.stream().map(row -> {
            String id = row.path("target_id").asText();
            var display = displays.get(id);
            return new LeaderboardEntryVO(row.path("rank").asInt(), id, display == null ? id : display.getName(),
                    display == null ? "" : display.getVersion(), suite.getName(), row.path("score").asDouble(),
                    decimal(row, "total_cost"), row.path("currency").asText(), finite(row, "efficiency"),
                    LocalDateTime.parse(row.path("evaluated_at").asText(), ANALYTICS_TIME).atOffset(ZoneOffset.UTC),
                    samplingPercent, row.path("sample_count").asLong(), row.path("scored_samples").asLong(),
                    row.path("sample_fingerprint").asText(), row.path("hits").asLong(),
                    row.path("cached_observations").asLong());
        }).toList();
        return new PageVO<>(items, total, page, size);
    }

    /**
     * 按错误模式分页读取报告难例。
     *
     * @param project 项目。
     * @param task 评测任务。
     * @param category 可选错误簇。
     * @param page 页码。
     * @param size 页大小。
     * @param http 已授权请求。
     * @return 报告难例。
     */
    public PageVO<BadcaseVO> badcases(
            String project, String task, String category, int page, int size, HttpServletRequest http) {
        return badcases(project, task, category, page, size, BADCASE_THRESHOLD, http);
    }

    /**
     * 按请求阈值分页读取难例。
     *
     * @param project 项目。
     * @param task 评测。
     * @param category 分类。
     * @param page 页码。
     * @param size 每页条数。
     * @param threshold 低分阈值。
     * @param http 会话。
     * @return 难例页。
     */
    public PageVO<BadcaseVO> badcases(String project, String task, String category, int page, int size,
            double threshold, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        var run = evaluations.run(project, task);
        var scoped = badcaseParams(project, run, page, size, threshold);
        if (run.getChildren().isEmpty()) {
            return new PageVO<>(List.of(), 0, page, size);
        }
        if (!category.isBlank() && !LABELS.containsKey(category)) {
            throw invalid("未知难例分类");
        }
        scoped.put("category", category);
        long total = queries().clusters(scoped).stream()
                .filter(row -> category.isBlank() || category.equals(row.path("category").asText()))
                .mapToLong(row -> row.path("total").asLong()).sum();
        if (total == 0) {
            return new PageVO<>(List.of(), 0, page, size);
        }

        var rows = queries().badcases(scoped, false);
        var suite = evaluations.suite(project, run.getRequest().getSuiteId());
        var ids = rows.stream().map(row -> row.path("sample_id").asText()).distinct().toList();
        Map<String, DatasetSampleVO> sources = ids.isEmpty() ? Map.of()
                : control.reportSamples(authorization.getInternalToken(), http.getHeader("Cookie"), project,
                        new EvalSourceSamplesRequest(suite.getDatasetId(), suite.getDatasetVersionId(), ids))
                        .stream().collect(Collectors.toMap(DatasetSampleVO::getId, Function.identity()));
        var feedback = feedbackProgress(project, task, ids, http);
        var result = rows.stream().map(row -> {
            String sample = row.path("sample_id").asText();
            String sut = row.path("target_id").asText();
            String kind = row.path("category").asText();
            var source = sources.get(sample);
            var payload = source == null ? Map.<String, Object>of() : source.getPayload();
            Object prompt = payload.getOrDefault("prompt", payload.getOrDefault("question",
                    payload.getOrDefault("messages", payload.getOrDefault("input", payload.get("text")))));
            Object expected = payload.getOrDefault("reference", payload.getOrDefault("answer", payload.get("label")));
            String message = LABELS.getOrDefault(kind, "低分样本");
            String failure = row.path("failure").asText();
            if (failure.matches("[A-Z0-9_]{1,80}")) {
                message += "（" + failure + "）";
            }
            var progress = feedback.get(sample);
            return new BadcaseVO(SutFingerprint.hash(List.of(sut, sample)), sample, sut, brief(prompt),
                    expected == null ? null : brief(expected), brief(row.path("prediction").asText()), message,
                    kind, finite(row, "low_score"), progress == null ? null : progress.getVersionId(), progress);
        }).toList();
        return new PageVO<>(result, total, page, size);
    }

    /**
     * 从控制面恢复真实导入进度，仅对已发布的目标版本查询复评结果。
     *
     * @param project 当前项目。
     * @param task 原评测任务。
     * @param ids 当前页源样本。
     * @param http 已授权请求。
     * @return 按样本索引的回流进度。
     */
    private Map<String, FeedbackProgressVO> feedbackProgress(
            String project, String task, List<String> ids, HttpServletRequest http) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        var receipts = scopes.feedback(project, task, ids);
        var lookup = new LinkedHashMap<String, String>();
        ids.forEach(id -> lookup.put(id, receipts.getOrDefault(id, "")));
        var progress = control.feedbackProgress(authorization.getInternalToken(), http.getHeader("Cookie"),
                project, new FeedbackLookupRequest(task, lookup));
        var published = progress.stream().filter(item -> item.getImportStatus() == TaskStatus.SUCCEEDED
                && "PUBLISHED".equals(item.getVersionStatus())).toList();
        if (!published.isEmpty()) {
            var versions = published.stream().map(FeedbackProgressVO::getVersionId).distinct().toList();
            var results = scopes.retests(project, versions, ids);
            published.forEach(item -> item.setRetests(results.getOrDefault(item.getVersionId(), Map.of())
                    .getOrDefault(item.getSampleId(), List.of())));
        }
        return progress.stream().collect(Collectors.toMap(FeedbackProgressVO::getSampleId, Function.identity()));
    }

    /**
     * 汇报整个评测运行的可解释错误模式。
     *
     * @param project 项目。
     * @param task 任务。
     * @param http 已授权请求。
     * @return 各错误标签及样本数。
     */
    public List<BadcaseClusterVO> clusters(String project, String task, HttpServletRequest http) {
        return clusters(project, task, BADCASE_THRESHOLD, http);
    }

    /**
     * 使用与分页一致的阈值聚合。
     *
     * @param project 项目。
     * @param task 评测。
     * @param threshold 低分阈值。
     * @param http 会话。
     * @return 分类统计。
     */
    public List<BadcaseClusterVO> clusters(String project, String task, double threshold, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        var run = evaluations.run(project, task);
        var scope = badcaseParams(project, run, 1, 1, threshold);
        if (run.getChildren().isEmpty()) {
            return List.of();
        }
        return queries().clusters(scope).stream().map(row -> {
            String category = row.path("category").asText();
            return new BadcaseClusterVO(category, LABELS.getOrDefault(category, "低分样本"), row.path("total").asLong());
        }).toList();
    }

    /**
     * 将真实候选按相同内容和归因转交控制面。
     *
     * @param project 项目。
     * @param task 聚合评测任务。
     * @param key 请求幂等键。
     * @param request 选择的难例。
     * @param http 已授权请求。
     * @return 已持久化的真实回流草稿。
     */
    public DatasetVersionVO feedback(
            String project, String task, String key, FeedbackSelectionRequest request, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.DATASET_WRITE);
        if (key.isBlank() || key.length() > 128) {
            throw invalid("需要有效的回流幂等键");
        }
        var run = evaluations.run(project, task);
        if (run.getChildren().isEmpty()) {
            throw invalid("评测尚无可回流样本");
        }
        var samples = request.getSampleIds().stream().distinct().sorted().toList();
        var params = badcaseParams(project, run, 1, 1,
                request.getThreshold() == null ? BADCASE_THRESHOLD : request.getThreshold());
        try {
            params.put("samples", Base64.getEncoder().encodeToString(json.writeValueAsBytes(samples)));
        } catch (JsonProcessingException exception) {
            throw invalid("样本选择格式无效");
        }
        Map<String, Set<String>> tags = new LinkedHashMap<>();
        queries().badcases(params, true).forEach(row -> tags.computeIfAbsent(row.path("sample_id").asText(),
                ignored -> new TreeSet<>()).add(row.path("category").asText()));
        if (!tags.keySet().equals(Set.copyOf(samples))) {
            throw invalid("存在不属于当前评测难例的样本");
        }
        var suite = evaluations.suite(project, run.getRequest().getSuiteId());
        var requestTags = tags.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                entry -> List.copyOf(entry.getValue())));
        return control.feedbackEvaluation(authorization.getInternalToken(), http.getHeader("Cookie"),
                http.getHeader("X-XSRF-TOKEN"), project, key, new EvalFeedbackTransfer(
                        task, suite.getDatasetId(), suite.getDatasetVersionId(), request.getDatasetId(), requestTags));
    }

    /** 按错误特征稳定分组，禁止把异常正文当成标签。 */
    private static final Map<String, String> LABELS = Map.of(
            "PREDICTION_FAILURE", "推理失败", "EVALUATOR_FAILURE", "评判未完成", "FORMAT_ERROR", "格式错误",
            "REFUSAL", "疑似拒答", "UNSUPPORTED_CLAIM", "疑似无依据内容", "TOOL_ARGUMENT", "工具参数问题",
            "LOW_SCORE", "评分低于阈值");

    /**
     * 查询必须依赖实际分析库。
     *
     * @return 已启用仓库。
     */
    private ReportQueries queries() {
        var repository = repositories.getIfAvailable();
        if (repository == null) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "评测分析尚未启用");
        }
        return repository;
    }

    /**
     * 获取同项目显示名称，资源不再可用时保留稳定标识。
     *
     * @param project 项目。
     * @param ids 目标。
     * @return 版本登记索引。
     */
    private Map<String, SutRegistrationVO> targets(String project, List<String> ids) {
        var result = new LinkedHashMap<String, SutRegistrationVO>();
        suts.findAll(project, ids).forEach(display -> result.put(display.getId(), display));
        return result;
    }

    /**
     * 获取套件绑定的归一化指标。
     *
     * @param project 项目。
     * @param suite 套件。
     * @return 指标键。
     */
    private List<String> bindings(String project, String suite) {
        return evaluations.bindings(project, suite).stream().map(EvalMetricBinding::getId)
                .filter(key -> !key.equals("hub.judge.pairwise")).distinct().sorted().toList();
    }

    /**
     * 使用真实会话核实已成功的推理任务。
     *
     * @param project 项目。
     * @param ids 子任务。
     * @param http 已授权请求。
     * @return 已成功子任务。
     */
    private Set<String> completed(String project, List<String> ids, HttpServletRequest http) {
        return Set.copyOf(control.completedReportTasks(authorization.getInternalToken(), http.getHeader("Cookie"),
                project, new ReportTaskScopeRequest(ids)));
    }

    /**
     * 显式定位回归候选。省略标识时选用该任务登记顺序的首个版本。
     *
     * @param run 固定评测。
     * @param selected 指定版本。
     * @return 校验后的标识。
     */
    private String choose(EvalRunSnapshot run, String selected) {
        if (selected == null || selected.isBlank()) {
            return run.getRequest().getSutIds().getFirst();
        }
        if (!run.getRequest().getSutIds().contains(selected)) {
            throw invalid("选择的被测版本不属于评测任务");
        }
        return selected;
    }

    /**
     * 创建分页参数。
     *
     * @param project 项目。
     * @param tasks 受控子任务。
     * @param page 页码。
     * @param size 每页大小。
     * @return 绑定值。
     */
    private Map<String, String> params(String project, List<String> tasks, int page, int size) {
        var params = new LinkedHashMap<>(ReportQueries.scope(project, tasks));
        params.put("size", Integer.toString(size));
        params.put("offset", Long.toString((long) (page - 1) * size));
        return params;
    }

    /**
     * 添加难例分界条件。
     *
     * @param project 项目。
     * @param run 任务。
     * @param page 页码。
     * @param size 页大小。
     * @param threshold 低分阈值。
     * @return 绑定值。
     */
    private Map<String, String> badcaseParams(String project, EvalRunSnapshot run, int page, int size,
            double threshold) {
        if (!(threshold > 0 && threshold <= 1)) {
            throw invalid("难例阈值须在 (0, 1] 内");
        }
        var params = params(project, List.copyOf(run.getChildren().values()), page, size);
        params.put("threshold", Double.toString(threshold));
        return params;
    }

    /**
     * 将工程观测追加到报告。
     *
     * @param target 聚合报告。
     * @param rows 工程观测。
     * @param names 版本显示索引。
     * @param key 工程指标。
     * @param name 显示名称。
     * @param unit 单位。
     */
    private void metric(List<ReportMetricVO> target, List<JsonNode> rows, Map<String, SutRegistrationVO> names,
            String key, String name, String unit) {
        var values = rows.stream().filter(row -> finite(row, key) != null)
                .map(row -> metricValue(row, names, finite(row, key), null, null)).toList();
        if (!values.isEmpty()) {
            target.add(new ReportMetricVO(key, name, unit, false, values));
        }
    }

    /**
     * 渲染一个 SUT 的真实观测。
     *
     * @param row 观测行。
     * @param names 版本显示索引。
     * @param value 数值。
     * @param low 置信下界。
     * @param high 置信上界。
     * @return 公开值。
     */
    private ReportMetricValueVO metricValue(JsonNode row, Map<String, SutRegistrationVO> names,
            double value, Double low, Double high) {
        String id = row.path("target_id").asText();
        return new ReportMetricValueVO(id, names.containsKey(id) ? names.get(id).getName() : id, value, low, high);
    }

    /**
     * 返回单一观测币种，否则使用部署币种并使跨币种总费用为空。
     *
     * @param rows 工程观测。
     * @return 币种。
     */
    private String currency(List<JsonNode> rows) {
        var values = rows.stream().map(row -> row.path("currency").asText())
                .filter(value -> value.matches("[A-Z]{3}")).distinct().toList();
        return values.size() == 1 ? values.getFirst() : pricing.getCurrency();
    }

    /**
     * 仅在所有实际预测具有同币种确定费用时汇总。
     *
     * @param rows 工程观测。
     * @param currency 统一币种。
     * @return 已知费用。
     */
    private BigDecimal totalCost(List<JsonNode> rows, String currency) {
        if (rows.isEmpty() || rows.stream().anyMatch(row -> decimal(row, "total_cost") == null
                || !currency.equals(row.path("currency").asText()))) {
            return null;
        }
        return rows.stream().map(row -> decimal(row, "total_cost")).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * 保持历史未知用量的语义。
     *
     * @param rows 工程观测。
     * @param key 计量键。
     * @return 可核实总量。
     */
    private Long tokens(List<JsonNode> rows, String key) {
        if (rows.isEmpty() || rows.stream().anyMatch(row -> row.path(key).isNull())) {
            return null;
        }
        return rows.stream().mapToLong(row -> row.path(key).asLong()).sum();
    }

    /**
     * 解析有限浮点观测。
     *
     * @param row 数据行。
     * @param key 指标。
     * @return 有限值或空。
     */
    private Double finite(JsonNode row, String key) {
        var node = row.path(key);
        double value = node.asDouble(Double.NaN);
        return Double.isFinite(value) ? value : null;
    }

    /**
     * 解析有效费用。
     *
     * @param row 数据行。
     * @param key 字段。
     * @return 十进制费用或空。
     */
    private BigDecimal decimal(JsonNode row, String key) {
        return row.path(key).isNumber() ? row.path(key).decimalValue() : null;
    }

    /**
     * 限制显示文本长度，明确表示节选。
     *
     * @param value 实际观测值。
     * @return 显示文本。
     */
    private String brief(Object value) {
        String text = value == null ? "" : value.toString();
        return text.codePointCount(0, text.length()) <= 8192
                ? text : text.substring(0, text.offsetByCodePoints(0, 8192)) + "…（节选）";
    }

    /**
     * 安全参数异常。
     *
     * @param message 固定文案。
     * @return 参数错误。
     */
    private HubException invalid(String message) {
        return new HubException(ErrorCode.INVALID_ARGUMENT, message);
    }

    /**
     * 按标签和目标独立汇总，不读取样本正文。
     *
     * @param project 项目。
     * @param task 评测。
     * @param http 会话。
     * @return 分片结果。
     */
    public List<SliceMetricVO> slices(String project, String task, HttpServletRequest http) {
        ProjectAuthorizationFilter.require(http, project, Permission.PROJECT_READ);
        var children = evaluations.run(project, task).getChildren();
        if (children.isEmpty()) {
            return List.of();
        }
        return queries().slices(project, List.copyOf(children.values())).stream().map(row -> {
            String tag = row.path("tag").asText();
            String metric = row.path("metric").asText();
            String target = row.path("target_id").asText();
            var ci = StatisticalTests.interval(row, task + target + tag + metric);
            return new SliceMetricVO(target, tag, metric, row.path("size").asLong(),
                    row.path("value").asDouble(), ci[0], ci[1]);
        }).toList();
    }

    /**
     * 查询套件历次完成评测。
     *
     * @param projectId 项目。
     * @param suiteId 套件。
     * @param sutId 可选目标。
     * @param windowDays 时间窗口。
     * @param performanceOnly 仅性能模式。
     * @param samplingPercent 可选采样比例。
     * @param request 认证请求。
     * @return 时间升序趋势点。
     */
    public List<TrendPointVO> trends(String projectId, String suiteId, String sutId, int windowDays,
            boolean performanceOnly, Integer samplingPercent, HttpServletRequest request) {
        ProjectAuthorizationFilter.require(request, projectId, Permission.PROJECT_READ);
        evaluations.suite(projectId, suiteId);
        var history = scopes.trends(projectId, suiteId, sutId, windowDays, performanceOnly,
                samplingPercent == null ? 0 : samplingPercent);
        var result = new ArrayList<TrendPointVO>();
        for (int start = 0; start < history.size(); start += 64) {
            var batch = history.subList(start, Math.min(history.size(), start + 64));
            var tasks = batch.stream().map(scope -> scope.getChild()).toList();
            var metrics = queries().metrics(projectId, tasks).stream()
                    .collect(Collectors.groupingBy(row -> row.path("eval_task_id").asText()));
            var usage = queries().engineering(projectId, tasks).stream()
                    .collect(Collectors.toMap(row -> row.path("eval_task_id").asText(), Function.identity()));
            for (var item : batch) {
                var row = usage.get(item.getChild());
                if (row == null || !item.getSutId().equals(row.path("target_id").asText())) {
                    continue;
                }
                long count = row.path("predictions").asLong();
                var cost = decimal(row, "total_cost");
                Double average = cost == null || count == 0 ? null
                        : cost.divide(BigDecimal.valueOf(count), MathContext.DECIMAL64).doubleValue();
                for (var metric : metrics.getOrDefault(item.getChild(), List.of())) {
                    String key = metric.path("metric").asText();
                    var ci = StatisticalTests.interval(metric, item.getTaskId() + key + item.getSutId());
                    result.add(new TrendPointVO(item.getTaskId(), item.getSutId(), item.getCreatedAt(),
                            item.getGateStatus(), key, finite(metric, "value"), ci[0], ci[1],
                            finite(row, "p95"), average, row.path("currency").asText(null)));
                }
            }
        }
        return result;
    }
}
