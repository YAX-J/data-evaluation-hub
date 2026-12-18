package com.hub.eval.mapper.sut;

import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** 保存推理样本断点及分析投递状态，通过领取代次隔离失效 Worker。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class InferenceCheckpointMapper {

    /** 评测服务的项目隔离数据库。 */
    private final NamedParameterJdbcTemplate jdbc;

    /**
     * 读取同一样本前一代的计量快照。
     *
     * @param project 项目。
     * @param task 子任务。
     * @param sample 样本。
     * @return 先前预测 JSON，缺失时为空。
     */
    public String priorPrediction(String project, String task, String sample) {
        return jdbc.query("""
                SELECT result_json->>'prediction_json' FROM inference_sample_checkpoints
                WHERE project_id = :project AND task_id = :task AND sample_id = :sample
                """, Map.of("project", project, "task", task, "sample", sample),
                (row, index) -> row.getString(1)).stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    /**
     * 登记本轮领取代次。
     *
     * @param project 项目。
     * @param task 任务。
     * @param attempt 控制面领取代次。
     * @return 是否持有最新代次。
     */
    public boolean begin(String project, String task, int attempt) {
        return jdbc.update("""
                INSERT INTO inference_run_epochs (project_id, task_id, attempt) VALUES (:project, :task, :attempt)
                ON CONFLICT (project_id, task_id) DO UPDATE SET attempt = excluded.attempt
                WHERE inference_run_epochs.attempt <= excluded.attempt
                """, Map.of("project", project, "task", task, "attempt", attempt)) == 1;
    }

    /**
     * 记录本轮样本的最终观测，成功行不可因恢复而被重做。
     *
     * @param project 项目。
     * @param task 任务。
     * @param sample 样本标识。
     * @param attempt 领取代次与分析库修订。
     * @param succeeded 是否得到有效预测。
     * @param tokens 实际新增计量。
     * @param body 待投递的 ClickHouse 行。
     * @return 是否接受此次观测。
     */
    public boolean save(
            String project, String task, String sample, int attempt, boolean succeeded, long tokens, String body) {
        return save(project, task, sample, attempt, succeeded, tokens, body, null);
    }

    /**
     * 保存分析结果及供项目盲测使用的题面快照。
     *
     * @param project 项目。
     * @param task 推理任务。
     * @param sample 样本标识。
     * @param attempt 当前领取代次。
     * @param succeeded 是否预测成功。
     * @param tokens 本次实际 Token。
     * @param body 分析结果 JSON。
     * @param prompt 盲测题面正文。
     * @return 是否持久化。
     */
    public boolean save(
            String project, String task, String sample, int attempt, boolean succeeded, long tokens,
            String body, String prompt) {
        var parameters = new MapSqlParameterSource("project", project).addValue("task", task)
                .addValue("sample", sample).addValue("attempt", attempt).addValue("succeeded", succeeded)
                .addValue("tokens", tokens).addValue("body", body).addValue("prompt", prompt);
        return jdbc.update("""
                WITH active_attempt AS (
                    SELECT attempt FROM inference_run_epochs
                    WHERE project_id = :project AND task_id = :task AND attempt = :attempt FOR SHARE
                )
                INSERT INTO inference_sample_checkpoints
                    (project_id, task_id, sample_id, revision, succeeded, billed_tokens, result_json, sample_prompt)
                SELECT :project, :task, :sample, attempt, :succeeded, :tokens, CAST(:body AS jsonb), :prompt
                FROM active_attempt
                ON CONFLICT (project_id, task_id, sample_id) DO UPDATE
                SET revision = excluded.revision, succeeded = excluded.succeeded,
                    billed_tokens = inference_sample_checkpoints.billed_tokens + excluded.billed_tokens,
                    result_json = excluded.result_json, sample_prompt = excluded.sample_prompt
                WHERE NOT inference_sample_checkpoints.succeeded
                  AND inference_sample_checkpoints.revision < excluded.revision
                """, parameters) == 1;
    }

    /**
     * 批量读取本页已成功的样本标识。
     *
     * @param project 项目。
     * @param task 任务。
     * @param samples 当前样本标识。
     * @return 不需要重新调用模型的样本集合。
     */
    public Set<String> completed(String project, String task, List<String> samples) {
        if (samples.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.queryForList("""
                SELECT sample_id FROM inference_sample_checkpoints
                WHERE project_id = :project AND task_id = :task AND succeeded AND sample_id IN (:samples)
                """, Map.of("project", project, "task", task, "samples", samples), String.class));
    }

    /**
     * 汇总最新持久化进度与所有实际累计 Token。
     *
     * @param project 项目。
     * @param task 任务。
     * @return 已观测、已成功和 Token 数三项数据。
     */
    public Map<String, Object> summary(String project, String task) {
        return jdbc.queryForMap("""
                SELECT count(*) AS observed, count(*) FILTER (WHERE succeeded) AS succeeded,
                    coalesce(sum(billed_tokens), 0) AS tokens
                FROM inference_sample_checkpoints WHERE project_id = :project AND task_id = :task
                """, Map.of("project", project, "task", task));
    }

    /**
     * 取得尚未投递的分析明细。
     *
     * @param project 项目。
     * @param task 任务。
     * @return 当前有界待投递队列。
     */
    public List<Map<String, Object>> pending(String project, String task) {
        return jdbc.queryForList("""
                SELECT sample_id, revision, result_json::text AS body FROM inference_sample_checkpoints
                WHERE project_id = :project AND task_id = :task AND published_revision < revision
                ORDER BY sample_id LIMIT 128
                """, Map.of("project", project, "task", task));
    }

    /**
     * 只确认已经实际写入 ClickHouse 的那一条修订。
     *
     * @param project 项目。
     * @param task 任务。
     * @param sample 样本。
     * @param revision 分析库接收的修订。
     */
    public void published(String project, String task, String sample, int revision) {
        jdbc.update("""
                UPDATE inference_sample_checkpoints SET published_revision = :revision
                WHERE project_id = :project AND task_id = :task AND sample_id = :sample
                  AND revision = :revision AND published_revision < :revision
                """, Map.of("project", project, "task", task, "sample", sample, "revision", revision));
    }

    /**
     * 通过未投递修订的部分索引统计项目积压，不受单次投递批量上限影响。
     *
     * @param project 已授权项目。
     * @return 尚未收到当前修订投递确认的断点数。
     */
    public long pendingCount(String project) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM inference_sample_checkpoints
                WHERE project_id = :project AND published_revision < revision
                """, Map.of("project", project), Long.class);
    }

    /**
     * 只接受对应不可变样本输入的成功预测。
     *
     * @param project 项目。
     * @param task 源子任务。
     * @param sample 样本。
     * @param hash 输入摘要。
     * @return 去掉报表扩展的预测。
     */
    public String replay(String project, String task, String sample, String hash) {
        return jdbc.queryForObject("""
                SELECT (CAST(result_json->>'prediction_json' AS jsonb) - 'reporting' - 'sampleTags')::text
                FROM inference_sample_checkpoints WHERE project_id = :project AND task_id = :task
                AND sample_id = :sample AND result_json->>'sample_hash' = :hash AND succeeded
                """, Map.of("project", project, "task", task, "sample", sample, "hash", hash), String.class);
    }
}
