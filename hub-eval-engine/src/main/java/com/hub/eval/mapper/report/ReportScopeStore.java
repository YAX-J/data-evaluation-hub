package com.hub.eval.mapper.report;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 只读评测任务范围与已返回的控制面回流版本引用。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class ReportScopeStore {

    /** 项目评测数据库。 */
    private final NamedParameterJdbcTemplate jdbc;

    /**
     * 按最新优先列出同套件子任务，超过查询容量时显式拒绝。
     *
     * @param project 项目。
     * @param suite 套件标识。
     * @return 子任务到被测版本的顺序映射。
     */
    public Map<String, String> children(String project, String suite) {
        var rows = jdbc.queryForList("""
                SELECT child.inference_task_id, child.target_id
                FROM evaluation_inference_runs child JOIN eval_tasks run
                    ON child.project_id = run.project_id AND child.eval_task_id = run.task_id
                WHERE child.project_id = :project AND run.suite_id = :suite
                ORDER BY run.created_at DESC, run.task_id DESC, child.target_id LIMIT 20001
                """, Map.of("project", project, "suite", suite));
        if (rows.size() > 20000) {
            throw new HubException(ErrorCode.CONFLICT, "该套件历史任务数超过实时排行榜查询上界");
        }
        Map<String, String> result = new LinkedHashMap<>();
        rows.forEach(row -> result.put((String) row.get("inference_task_id"), (String) row.get("target_id")));
        return result;
    }

    /**
     * 确认控制面返回的版本已与本次选择关联。
     *
     * @param project 项目。
     * @param task 评测任务。
     * @param samples 选择的样本。
     * @param version 真实版本。
     */
    @Transactional
    public void saveFeedback(String project, String task, List<String> samples, String version) {
        for (String sample : samples) {
            jdbc.update("""
                    INSERT INTO evaluation_feedback_receipts(project_id, eval_task_id, sample_id, version_id)
                    VALUES (:project, :task, :sample, :version)
                    ON CONFLICT DO NOTHING
                    """, Map.of("project", project, "task", task, "sample", sample, "version", version));
        }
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
