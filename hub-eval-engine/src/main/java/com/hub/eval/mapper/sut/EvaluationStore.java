package com.hub.eval.mapper.sut;

import com.hub.core.bo.eval.TaskTemplateSnapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.bo.eval.EvalReconcileCandidate;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.eval.EvalSuiteRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.TaskStatus;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.eval.EvalSampleScoreVO;
import com.hub.core.vo.eval.EvalSuiteVO;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** 持久化套件版本及同一评测的控制面子任务关联。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class EvaluationStore {

    /** 父运行固定配置与其项目内的实际推理子任务，在同一个查询中读取。 */
    private static final String RUN_SNAPSHOT = """
            SELECT t.task_id, t.config_snapshot, t.request_hash, t.created_at, t.error_code,
                coalesce((SELECT jsonb_object_agg(child.target_id, child.inference_task_id)
                  FROM evaluation_inference_runs child
                  WHERE child.project_id = t.project_id AND child.eval_task_id = t.task_id), '{}'::jsonb) AS children
            FROM eval_tasks t
            """;

    /** 评测运行和报告按名称、套件 ID 或父运行 ID 搜索。 */
    private static final String RUN_SEARCH = """
            WHERE t.project_id = :project AND (strpos(lower(t.name), lower(:query)) > 0
               OR strpos(lower(t.suite_id), lower(:query)) > 0 OR strpos(lower(t.task_id), lower(:query)) > 0)
            """;

    /** 可由原幂等提交继续分发的父任务错误。 */
    private static final String INCOMPLETE_SUBMISSION = "EVALUATION_SUBMISSION_INCOMPLETE";

    /** 缺失版本已放弃补提，已接收版本正在或已经停止。 */
    public static final String CANCELLED_SUBMISSION = "EVALUATION_SUBMISSION_CANCELLED";

    /** 评测库专用 JDBC。 */
    private final NamedParameterJdbcTemplate jdbc;

    /** 固定 JSON 快照编码。 */
    private final ObjectMapper json;

    /**
     * 保存已经授权且冻结的套件。
     *
     * @param project 项目。
     * @param request 套件请求。
     * @param split 发布数据包含的分区。
     * @param metrics 固定评判器绑定。
     * @return 持久化视图。
     */
    public EvalSuiteVO createSuite(String project, EvalSuiteRequest request, String split, List<EvalMetricBinding> metrics) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO eval_suites (suite_id, project_id, name, dataset_id, dataset_version_id, split,
                    evaluator_snapshot, config, task_template_snapshot)
                VALUES (:id, :project, :name, :dataset, :version, :split, CAST(:metrics AS jsonb),
                    CAST(:config AS jsonb) - 'taskTemplate', CAST(:config AS jsonb)->'taskTemplate')
                """, Map.of("id", id, "project", project, "name", request.getName(), "dataset", request.getDatasetId(),
                "version", request.getDatasetVersionId(), "split", split, "metrics", encode(metrics),
                "config", encode(request.getConfig())));
        return suite(project, id);
    }

    /**
     * 查询同项目的冻结套件。
     *
     * @param project 项目。
     * @param id 套件标识。
     * @return 套件。
     */
    public EvalSuiteVO suite(String project, String id) {
        return jdbc.query("SELECT * FROM eval_suites WHERE project_id = :project AND suite_id = :id",
                Map.of("project", project, "id", id), this::suiteRow).stream().findFirst()
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "评测套件不存在"));
    }

    /**
     * 查询同项目套件分页。
     *
     * @param project 项目。
     * @param query 搜索关键字。
     * @param size 页大小。
     * @param offset 起点。
     * @return 套件列表。
     */
    public List<EvalSuiteVO> suites(String project, String query, int size, long offset) {
        return jdbc.query("""
                SELECT * FROM eval_suites WHERE project_id = :project AND strpos(lower(name), lower(:query)) > 0
                ORDER BY created_at DESC, suite_id LIMIT :size OFFSET :offset
                """, Map.of("project", project, "query", query, "size", size, "offset", offset), this::suiteRow);
    }

    /**
     * 读取已冻结的评判器及各自参数。
     *
     * @param project 项目。
     * @param id 套件。
     * @return 运行时绑定。
     */
    public List<EvalMetricBinding> bindings(String project, String id) {
        return jdbc.query("""
                SELECT evaluator_snapshot FROM eval_suites WHERE project_id = :project AND suite_id = :id
                """, Map.of("project", project, "id", id),
                (row, index) -> decode(row.getString(1), new TypeReference<List<EvalMetricBinding>>() {}))
                .stream().findFirst().orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "评测套件不存在"));
    }

    /**
     * 以作者和请求幂等键固定聚合任务。
     *
     * @param project 项目。
     * @param subject 当前真实身份。
     * @param key 请求幂等键。
     * @param request 固定请求。
     * @param hash 规范化请求摘要。
     * @return 可重放的任务快照。
     */
    public EvalRunSnapshot reserve(String project, String subject, String key, EvalRunRequest request, String hash) {
        jdbc.update("""
                INSERT INTO eval_tasks (task_id, project_id, suite_id, name, requested_by, idempotency_key,
                    request_hash, config_snapshot, reconcile_at)
                VALUES (:id, :project, :suite, :name, :subject, :key, :hash, CAST(:config AS jsonb),
                    now() + interval '2 minutes')
                ON CONFLICT (project_id, requested_by, idempotency_key) DO NOTHING
                """, Map.of("id", UUID.randomUUID().toString(), "project", project, "suite", request.getSuiteId(),
                "name", request.getName(), "subject", subject, "key", key, "hash", hash, "config", encode(request)));
        String id = jdbc.queryForObject("""
                SELECT task_id FROM eval_tasks WHERE project_id = :project AND requested_by = :subject
                  AND idempotency_key = :key
                """, Map.of("project", project, "subject", subject, "key", key), String.class);
        var run = run(project, id);
        if (!hash.equals(run.getRequestHash())) {
            throw new HubException(ErrorCode.CONFLICT, "相同评测幂等键配置不一致");
        }
        return run;
    }

    /**
     * 关联根据固定父任务幂等提交的真实子任务。
     *
     * @param project 项目。
     * @param id 评测任务。
     * @param target 被测版本。
     * @param child 真实推理任务。
     */
    public void link(String project, String id, String target, String child) {
        jdbc.update("""
                INSERT INTO evaluation_inference_runs (project_id, eval_task_id, target_id, inference_task_id)
                VALUES (:project, :id, :target, :child)
                ON CONFLICT (project_id, eval_task_id, target_id) DO NOTHING
                """, Map.of("project", project, "id", id, "target", target, "child", child));
    }

    /**
     * 为本次分发占用父运行。进程退出后租约到期即可安全核对控制面收据。
     *
     * @param project 项目。
     * @param id 父运行。
     * @param token 本次分发实例。
     * @return 是否占用成功。
     */
    public boolean beginDispatch(String project, String id, UUID token) {
        return jdbc.update("""
                UPDATE eval_tasks SET dispatch_token = :token, dispatch_until = now() + interval '2 minutes'
                WHERE project_id = :project AND task_id = :id AND status <> 'SUCCEEDED'
                  AND error_code IS DISTINCT FROM :cancelled
                  AND (dispatch_until IS NULL OR dispatch_until <= now())
                """, Map.of("project", project, "id", id, "token", token, "cancelled", CANCELLED_SUBMISSION)) == 1;
    }

    /**
     * 在每次远程提交前续期，阻止已被其他重试接替的进程继续写入。
     *
     * @param project 项目。
     * @param id 父运行。
     * @param token 本次分发实例。
     * @return 本次分发仍拥有有效租约。
     */
    public boolean renewDispatch(String project, String id, UUID token) {
        return jdbc.update("""
                UPDATE eval_tasks SET dispatch_until = now() + interval '2 minutes'
                WHERE project_id = :project AND task_id = :id AND dispatch_token = :token AND dispatch_until > now()
                """, Map.of("project", project, "id", id, "token", token)) == 1;
    }

    /**
     * 保存本次同步分发结果，保留已经成功的真实关联并释放租约。
     *
     * @param project 项目。
     * @param id 父运行。
     * @param token 本次分发实例。
     * @param failed 本次分发是否失败。
     */
    public void finishDispatch(String project, String id, UUID token, boolean failed) {
        jdbc.update("""
                UPDATE eval_tasks SET dispatch_token = NULL, dispatch_until = NULL,
                    reconcile_at = CASE WHEN status = 'SUCCEEDED' THEN NULL ELSE now() END,
                    status = CASE WHEN :failed AND (SELECT count(*) FROM evaluation_inference_runs child
                        WHERE child.project_id = :project AND child.eval_task_id = :id)
                        < jsonb_array_length(config_snapshot->'sutIds') THEN 'FAILED' ELSE status END,
                    error_code = CASE WHEN :failed AND (SELECT count(*) FROM evaluation_inference_runs child
                        WHERE child.project_id = :project AND child.eval_task_id = :id)
                        < jsonb_array_length(config_snapshot->'sutIds') THEN :error ELSE NULL END
                WHERE project_id = :project AND task_id = :id AND dispatch_token = :token
                """, Map.of("project", project, "id", id, "token", token, "failed", failed, "error", INCOMPLETE_SUBMISSION));
    }

    /**
     * 完成部分提交的取消，防止旧幂等请求再次创建缺失任务。
     *
     * @param project 项目。
     * @param id 评测任务。
     * @param token 分发互斥租约。
     */
    public void finishCancelledDispatch(String project, String id, UUID token) {
        jdbc.update("""
                UPDATE eval_tasks SET dispatch_token = NULL, dispatch_until = NULL, reconcile_at = now(),
                    status = 'RUNNING', error_code = :error
                WHERE project_id = :project AND task_id = :id AND dispatch_token = :token
                """, Map.of("project", project, "id", id, "token", token, "error", CANCELLED_SUBMISSION));
    }

    /**
     * 获取子任务回执核对所需的固定提交主体。
     *
     * @param project 已授权项目。
     * @param id 已存在的评测任务。
     * @return 原提交者。
     */
    public String submitter(String project, String id) {
        return jdbc.queryForObject("""
                SELECT requested_by FROM eval_tasks WHERE project_id = :project AND task_id = :id
                """, Map.of("project", project, "id", id), String.class);
    }

    /**
     * 领取有限数量的父运行。在多个实例间跳过已锁定行，进程退出后可再次领取。
     *
     * @param size 每轮最大父任务数。
     * @return 已领取的持久化父运行。
     */
    public List<EvalReconcileCandidate> claimReconciliation(int size) {
        return jdbc.query("""
                WITH due AS (
                    SELECT task_id FROM eval_tasks
                    WHERE reconcile_at <= now() AND status <> 'SUCCEEDED'
                      AND (dispatch_until IS NULL OR dispatch_until <= now())
                      AND jsonb_typeof(config_snapshot->'sutIds') = 'array'
                    ORDER BY reconcile_at, task_id LIMIT :size FOR UPDATE SKIP LOCKED
                )
                UPDATE eval_tasks t SET reconcile_at = now() + interval '30 seconds'
                FROM due WHERE t.task_id = due.task_id
                RETURNING t.project_id, t.task_id, t.requested_by, t.reconcile_at
                """, Map.of("size", size), (row, index) -> new EvalReconcileCandidate(
                row.getString("project_id"), row.getString("task_id"), row.getString("requested_by"),
                row.getObject("reconcile_at", OffsetDateTime.class)));
    }

    /**
     * 汇报核对结果；成功父任务进入报告索引，缺失分发提供手动补提入口。
     *
     * @param candidate 本次领取的父运行及到期令牌。
     * @param incomplete 控制面尚无部分子任务。
     * @param status 根据权威回执计算的父任务状态。
     * @param settled 当前父运行无需再后台轮询。
     */
    public void reconcile(EvalReconcileCandidate candidate, boolean incomplete, TaskStatus status, boolean settled) {
        jdbc.update("""
                UPDATE eval_tasks SET
                    status = :status,
                    error_code = CASE WHEN error_code = :cancelled THEN error_code
                        WHEN :incomplete THEN :error ELSE NULL END,
                    reconcile_at = CASE WHEN :settled THEN NULL ELSE reconcile_at END
                WHERE project_id = :project AND task_id = :id AND status <> 'SUCCEEDED' AND reconcile_at = :claimedUntil
                  AND (dispatch_until IS NULL OR dispatch_until <= now())
                """, Map.of("project", candidate.getProjectId(), "id", candidate.getId(), "incomplete", incomplete,
                "status", status.name(), "settled", settled, "error", INCOMPLETE_SUBMISSION,
                "cancelled", CANCELLED_SUBMISSION,
                "claimedUntil", candidate.getRetryAt()));
    }

    /**
     * 调度用户操作后的状态投影刷新。
     *
     * @param project 项目。
     * @param id 父评测。
     */
    public void scheduleReconciliation(String project, String id) {
        jdbc.update("""
                UPDATE eval_tasks SET reconcile_at = now()
                WHERE project_id = :project AND task_id = :id AND status <> 'SUCCEEDED'
                """, Map.of("project", project, "id", id));
    }

    /**
     * 为已由权威子任务观测证实完成的父运行建立报告索引。
     *
     * @param project 项目。
     * @param id 父评测。
     */
    public void markSucceeded(String project, String id) {
        jdbc.update("""
                UPDATE eval_tasks SET status = 'SUCCEEDED', reconcile_at = NULL, error_code = NULL
                WHERE project_id = :project AND task_id = :id AND status <> 'SUCCEEDED'
                """, Map.of("project", project, "id", id));
    }

    /**
     * 读取项目评测快照。
     *
     * @param project 项目。
     * @param id 评测标识。
     * @return 可用的聚合快照。
     */
    public EvalRunSnapshot run(String project, String id) {
        return jdbc.query(RUN_SNAPSHOT + """
                WHERE t.project_id = :project AND t.task_id = :id
                """, Map.of("project", project, "id", id), this::runRow).stream().findFirst()
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "评测任务不存在"));
    }

    /**
     * 校验当前身份是否为评测的原提交者。
     *
     * @param project 项目。
     * @param id 父运行标识。
     * @param subject 当前已验证会话的主体。
     * @return 是否由当前主体提交。
     */
    public boolean submittedBy(String project, String id, String subject) {
        return subject != null && Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM eval_tasks WHERE project_id = :project AND task_id = :id AND requested_by = :subject
                )
                """, Map.of("project", project, "id", id, "subject", subject), Boolean.class));
    }

    /**
     * 按创建顺序读取项目评测标识。
     *
     * @param project 项目。
     * @param query 搜索词。
     * @param size 页大小。
     * @param offset 开始位置。
     * @return 本页真实标识。
     */
    public List<EvalRunSnapshot> runs(String project, String query, int size, long offset) {
        return jdbc.query(RUN_SNAPSHOT + RUN_SEARCH + """
                ORDER BY t.created_at DESC, t.task_id LIMIT :size OFFSET :offset
                """, Map.of("project", project, "query", query, "size", size, "offset", offset), this::runRow);
    }

    /**
     * 在数据库分页前应用固定套件、被测版本和最近一次父状态观测。
     *
     * @param project 已授权项目。
     * @param query 搜索词。
     * @param status 可选状态。
     * @param suite 可选套件。
     * @param sut 可选被测版本。
     * @param page 页码。
     * @param size 页大小。
     * @return 过滤后的父运行和总数。
     */
    public PageVO<EvalRunSnapshot> runsPage(
            String project, String query, TaskStatus status, String suite, String sut, int page, int size) {
        var values = new LinkedHashMap<String, Object>(
                Map.of("project", project, "query", query, "size", size, "offset", (page - 1L) * size));
        var filter = new StringBuilder(RUN_SEARCH);
        if (status != null) {
            filter.append(" AND t.status = :status");
            values.put("status", status.name());
        }
        if (suite != null) {
            filter.append(" AND t.suite_id = :suite");
            values.put("suite", suite);
        }
        if (sut != null) {
            filter.append(" AND jsonb_exists(t.config_snapshot->'sutIds', :sut)");
            values.put("sut", sut);
        }
        var pageItems = jdbc.query(RUN_SNAPSHOT + filter + "\n" + """
                ORDER BY t.created_at DESC, t.task_id LIMIT :size OFFSET :offset
                """, values, this::runRow);
        long total = jdbc.queryForObject("SELECT count(*) FROM eval_tasks t " + filter, values, Long.class);
        return new PageVO<>(pageItems, total, page, size);
    }

    /**
     * 直接从已成功的父运行索引读取一页报告。
     *
     * @param project 项目。
     * @param query 搜索词。
     * @param page 页码。
     * @param size 页大小。
     * @return 报告对应的父运行快照与总数。
     */
    public PageVO<EvalRunSnapshot> succeeded(String project, String query, int page, int size) {
        return runsPage(project, query, TaskStatus.SUCCEEDED, null, null, page, size);
    }

    /**
     * 统计同一项目搜索结果。
     *
     * @param project 项目。
     * @param query 搜索词。
     * @param suites 是否查套件。
     * @return 项目记录数。
     */
    public long count(String project, String query, boolean suites) {
        String sql = suites
                ? "SELECT count(*) FROM eval_suites WHERE project_id = :project AND strpos(lower(name), lower(:query)) > 0"
                : "SELECT count(*) FROM eval_tasks t " + RUN_SEARCH;
        return jdbc.queryForObject(sql,
                Map.of("project", project, "query", query), Long.class);
    }

    /**
     * 按样本读取当前断点的最新有效评分。
     *
     * @param project 项目。
     * @param id 评测任务。
     * @param page 页码。
     * @param size 页大小。
     * @return 当前样本评分。
     */
    public PageVO<EvalSampleScoreVO> scores(String project, String id, int page, int size) {
        String source = """
                 FROM evaluation_inference_runs child JOIN inference_sample_checkpoints result
                   ON child.project_id = result.project_id AND child.inference_task_id = result.task_id
                 WHERE child.project_id = :project AND child.eval_task_id = :id
                """;
        var values = Map.of("project", project, "id", id, "size", size, "offset", (long) (page - 1) * size);
        var records = jdbc.query("""
                SELECT result.sample_id, child.target_id,
                    coalesce(result.result_json->>'scores', '{}') AS scores,
                    coalesce(result.result_json->>'reasons', '{}') AS reasons,
                    result.result_json->>'error_code' AS error
                """ + source + " ORDER BY child.target_id, result.sample_id LIMIT :size OFFSET :offset",
                values, (row, index) -> new EvalSampleScoreVO(row.getString("sample_id"), row.getString("target_id"),
                        decode(row.getString("scores"), new TypeReference<>() {}),
                        decode(row.getString("reasons"), new TypeReference<>() {}), row.getString("error")));
        long total = jdbc.queryForObject("SELECT count(*)" + source, values, Long.class);
        return new PageVO<>(records, total, page, size);
    }

    /**
     * 将持久化套件映射为公开结构。
     *
     * @param row 当前行。
     * @param index 行索引。
     * @return 套件。
     * @throws SQLException 读取数据库失败。
     */
    private EvalSuiteVO suiteRow(ResultSet row, int index) throws SQLException {
        var config = decode(row.getString("config"), new TypeReference<Map<String, Object>>() {});
        if (row.getString("task_template_snapshot") != null) {
            config.put("taskTemplate", decode(row.getString("task_template_snapshot"),
                    new TypeReference<Map<String, Object>>() {}));
        }
        List<EvalMetricBinding> bindings = decode(row.getString("evaluator_snapshot"), new TypeReference<>() {});
        return EvalSuiteVO.builder().id(row.getString("suite_id")).name(row.getString("name"))
                .datasetId(row.getString("dataset_id")).datasetVersionId(row.getString("dataset_version_id"))
                .evaluatorIds(bindings.stream().map(EvalMetricBinding::getReference).toList())
                .config(config)
                .createdAt(row.getObject("created_at", OffsetDateTime.class)).build();
    }

    /**
     * 将固定投影恢复为任务快照。
     *
     * @param row 当前行。
     * @param index 行索引。
     * @return 任务快照。
     * @throws SQLException 读取失败。
     */
    private EvalRunSnapshot runRow(ResultSet row, int index) throws SQLException {
        String error = row.getString("error_code");
        return new EvalRunSnapshot(row.getString("task_id"),
                decode(row.getString("config_snapshot"), new TypeReference<EvalRunRequest>() {}),
                row.getString("request_hash"), decode(row.getString("children"), new TypeReference<LinkedHashMap<String, String>>() {}),
                row.getObject("created_at", OffsetDateTime.class),
                INCOMPLETE_SUBMISSION.equals(error) || CANCELLED_SUBMISSION.equals(error) ? error : null);
    }

    /**
     * 安全编码项目快照。
     *
     * @param value 受控对象。
     * @return JSON。
     */
    public String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "评测参数不能序列化");
        }
    }

    /**
     * 读取持久化强类型 JSON。
     *
     * @param value JSON。
     * @param type 结构类型。
     * @param <T> 目标类型。
     * @return 结构化快照。
     */
    private <T> T decode(String value, TypeReference<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "无法读取评测快照");
        }
    }

    /**
     * 将已发布模板转换为可持久化的 JSON 对象。
     *
     * @param snapshot 发布快照。
     * @return 字段映射。
     */
    public Map<String, Object> templateFields(TaskTemplateSnapshot snapshot) {
        return json.convertValue(snapshot, new TypeReference<>() {});
    }

    /**
     * 恢复套件冻结的模板。
     *
     * @param config 套件配置。
     * @return 模板，旧套件为空。
     */
    public TaskTemplateSnapshot template(Map<String, Object> config) {
        return json.convertValue(config.get("taskTemplate"), TaskTemplateSnapshot.class);
    }

    /**
     * 按父任务恢复重评来源，源任务丢失时禁止转入普通推理。
     *
     * @param project 项目。
     * @param task 当前父任务。
     * @return 来源子任务，非重评为空。
     */
    public Map<String, String> sourceTasks(String project, String task) {
        String source = run(project, task).getRequest().getSourceEvaluationId();
        if (source == null) {
            return Map.of();
        }
        var children = run(project, source).getChildren();
        if (children.isEmpty()) {
            throw new HubException(ErrorCode.CONFLICT, "重评来源缺失");
        }
        return children;
    }

    /**
     * 统计同项目子任务可读取的成功快照，供提交前核对。
     *
     * @param project 项目。
     * @param child 原始子任务。
     * @return 预测条数。
     */
    public long predictions(String project, String child) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM inference_sample_checkpoints
                WHERE project_id = :project AND task_id = :child AND succeeded
                  AND result_json->>'prediction_json' <> ''
                  AND jsonb_typeof(CAST(result_json->>'prediction_json' AS jsonb)->'output') = 'object'
                """, Map.of("project", project, "child", child), Long.class);
    }
}
