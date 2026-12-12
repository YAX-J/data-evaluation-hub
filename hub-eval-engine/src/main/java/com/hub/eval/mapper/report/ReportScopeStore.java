package com.hub.eval.mapper.report;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.report.FeedbackRetestVO;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只读评测任务范围与已返回的控制面回流版本引用。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class ReportScopeStore {

    /** 项目评测数据库。 */
    private final NamedParameterJdbcTemplate jdbc;

    /**
     * 在数据库按实际抽样比例筛选已成功的父任务，再取各登记版本最近一次运行。
     *
     * @param project 项目。
     * @param suite 套件。
     * @param percent 抽样百分比，100 为正式榜。
     * @param search 名称或版本搜索。
     * @return 子任务到被测版本的映射。
     */
    public Map<String, String> children(String project, String suite, int percent, String search) {
        var rows = jdbc.queryForList("""
                SELECT DISTINCT ON (child.target_id) child.inference_task_id, child.target_id
                FROM evaluation_inference_runs child JOIN eval_tasks run
                    ON child.project_id = run.project_id AND child.eval_task_id = run.task_id
                JOIN eval_targets target ON target.project_id=child.project_id AND target.target_id=child.target_id
                WHERE child.project_id = :project AND run.suite_id = :suite AND run.status='SUCCEEDED'
                    AND run.config_snapshot->'samplingRate' = to_jsonb(:percent / 100.0)
                    AND (:search='' OR strpos(lower(target.name),lower(:search))>0
                        OR strpos(lower(target.sut_version),lower(:search))>0)
                ORDER BY child.target_id, run.created_at DESC, run.task_id DESC LIMIT 201
                """, Map.of("project", project, "suite", suite, "percent", percent, "search", search.strip()));
        if (rows.size() > 200) {
            throw new HubException(ErrorCode.CONFLICT, "符合条件的版本超过 200 个，请按名称或版本缩小范围");
        }
        Map<String, String> result = new LinkedHashMap<>();
        rows.forEach(row -> result.put((String) row.get("inference_task_id"), (String) row.get("target_id")));
        return result;
    }

    /**
     * 按发布版本选最近一次成功全量复评，限当前页样本且必须存在成功断点。
     *
     * @param project 当前项目。
     * @param versions 本页已发布回流版本。
     * @param samples 当前页样本。
     * @return 回流版本、原始样本到各被测版本复评结果的映射。
     */
    public Map<String, Map<String, List<FeedbackRetestVO>>> retests(
            String project, List<String> versions, List<String> samples) {
        Map<String, Map<String, List<FeedbackRetestVO>>> results = new LinkedHashMap<>();
        if (versions.isEmpty() || samples.isEmpty()) {
            return results;
        }
        jdbc.query("""
                WITH latest AS (
                    SELECT DISTINCT ON (s.dataset_version_id) s.dataset_version_id, s.suite_id
                    FROM eval_suites s JOIN eval_tasks r ON r.project_id=s.project_id AND r.suite_id=s.suite_id
                    WHERE s.project_id=:project AND s.dataset_version_id IN (:versions) AND r.status='SUCCEEDED'
                        AND r.config_snapshot->'samplingRate'='1'::jsonb
                    ORDER BY s.dataset_version_id, r.created_at DESC, r.task_id DESC
                ), candidates AS (
                    SELECT DISTINCT ON (l.dataset_version_id, child.target_id)
                        l.*, r.task_id, child.target_id, child.inference_task_id
                    FROM latest l JOIN eval_tasks r ON r.project_id=:project AND r.suite_id=l.suite_id
                    JOIN evaluation_inference_runs child ON child.project_id=r.project_id AND child.eval_task_id=r.task_id
                    WHERE r.status='SUCCEEDED' AND r.config_snapshot->'samplingRate'='1'::jsonb
                    ORDER BY l.dataset_version_id, child.target_id, r.created_at DESC, r.task_id DESC
                )
                SELECT c.*, p.sample_id,
                    (SELECT min(CAST(value AS double precision)) FROM jsonb_each_text(p.result_json->'scores')) AS score
                FROM candidates c JOIN inference_sample_checkpoints p
                    ON p.project_id=:project AND p.task_id=c.inference_task_id
                WHERE p.sample_id IN (:samples) AND p.succeeded ORDER BY c.target_id
                """, Map.of("project", project, "versions", versions, "samples", samples), row -> {
            var result = new FeedbackRetestVO(row.getString("task_id"), row.getString("suite_id"),
                    row.getString("target_id"), row.getObject("score", Double.class));
            results.computeIfAbsent(row.getString("dataset_version_id"), key -> new LinkedHashMap<>())
                    .computeIfAbsent(row.getString("sample_id"), key -> new ArrayList<>()).add(result);
        });
        return results;
    }

    /**
     * 读取当前页样本最近一次回流操作。
     *
     * @param project 项目。
     * @param task 评测任务。
     * @param samples 当前页。
     * @return 样本到已创建版本的映射。
     */
    public Map<String, String> feedback(String project, String task, List<String> samples) {
        if (samples.isEmpty()) {
            return Map.of();
        }
        var rows = jdbc.queryForList("""
                SELECT DISTINCT ON (sample_id) sample_id, version_id
                FROM evaluation_feedback_receipts WHERE project_id = :project AND eval_task_id = :task
                AND sample_id IN (:samples)
                ORDER BY sample_id, created_at DESC, version_id DESC
                """, Map.of("project", project, "task", task, "samples", samples));
        Map<String, String> result = new LinkedHashMap<>();
        rows.forEach(row -> result.put((String) row.get("sample_id"), (String) row.get("version_id")));
        return result;
    }
}
