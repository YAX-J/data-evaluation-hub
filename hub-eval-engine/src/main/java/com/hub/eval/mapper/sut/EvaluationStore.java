package com.hub.eval.mapper.sut;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.eval.EvalSuiteRequest;
import com.hub.core.enums.ErrorCode;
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
                    evaluator_snapshot, config)
                VALUES (:id, :project, :name, :dataset, :version, :split, CAST(:metrics AS jsonb), CAST(:config AS jsonb))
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
                    request_hash, config_snapshot)
                VALUES (:id, :project, :suite, :name, :subject, :key, :hash, CAST(:config AS jsonb))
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
     * 读取项目评测快照。
     *
     * @param project 项目。
     * @param id 评测标识。
     * @return 可用的聚合快照。
     */
    public EvalRunSnapshot run(String project, String id) {
        return jdbc.query("""
                SELECT t.task_id, t.config_snapshot, t.request_hash, t.created_at,
                    coalesce((SELECT jsonb_object_agg(child.target_id, child.inference_task_id)
                      FROM evaluation_inference_runs child
                      WHERE child.project_id = t.project_id AND child.eval_task_id = t.task_id), '{}'::jsonb) AS children
                FROM eval_tasks t WHERE t.project_id = :project AND t.task_id = :id
                """, Map.of("project", project, "id", id), this::runRow).stream().findFirst()
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "评测任务不存在"));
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
    public List<String> runs(String project, String query, int size, long offset) {
        return jdbc.queryForList("""
                SELECT task_id FROM eval_tasks WHERE project_id = :project AND strpos(lower(name), lower(:query)) > 0
                ORDER BY created_at DESC, task_id LIMIT :size OFFSET :offset
                """, Map.of("project", project, "query", query, "size", size, "offset", offset), String.class);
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
        String table = suites ? "eval_suites" : "eval_tasks";
        return jdbc.queryForObject("SELECT count(*) FROM " + table
                + " WHERE project_id = :project AND strpos(lower(name), lower(:query)) > 0",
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
        List<EvalMetricBinding> bindings = decode(row.getString("evaluator_snapshot"), new TypeReference<>() {});
        return EvalSuiteVO.builder().id(row.getString("suite_id")).name(row.getString("name"))
                .datasetId(row.getString("dataset_id")).datasetVersionId(row.getString("dataset_version_id"))
                .evaluatorIds(bindings.stream().map(EvalMetricBinding::getReference).toList())
                .config(decode(row.getString("config"), new TypeReference<>() {}))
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
        return new EvalRunSnapshot(row.getString("task_id"),
                decode(row.getString("config_snapshot"), new TypeReference<EvalRunRequest>() {}),
                row.getString("request_hash"), decode(row.getString("children"), new TypeReference<LinkedHashMap<String, String>>() {}),
                row.getObject("created_at", OffsetDateTime.class));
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
}
