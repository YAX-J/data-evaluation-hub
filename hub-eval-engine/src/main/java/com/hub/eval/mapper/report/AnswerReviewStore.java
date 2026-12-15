package com.hub.eval.mapper.report;

import com.hub.core.dto.report.AnswerReviewRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.report.AnswerReviewVO;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/** 与逐题评分共用推理断点，复核仅追加独立记录。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class AnswerReviewStore {

    /** 由父任务关联子任务，禁止直接传入任意推理任务。 */
    private static final String TARGET = """
            FROM evaluation_inference_runs child JOIN inference_sample_checkpoints result
              ON child.project_id = result.project_id AND child.inference_task_id = result.task_id
            WHERE child.project_id = :project AND child.eval_task_id = :task
              AND child.target_id = :sut
            """;

    /** 单题操作额外限定题号。 */
    private static final String OBSERVATION = TARGET + " AND result.sample_id = :sample ";

    /** 评测库。 */
    private final NamedParameterJdbcTemplate jdbc;

    /**
     * 只统计当前项目、父任务和版本共同关联的推理断点。
     *
     * @param project 项目。
     * @param task 评测父任务。
     * @param sut 被测版本。
     * @return 当前版本样本总数。
     */
    public long count(String project, String task, String sut) {
        return jdbc.queryForObject("SELECT COUNT(*) " + TARGET, scope(project, task, sut, null), Long.class);
    }

    /**
     * 按稳定题号顺序读取一页断点，不将私有内容直接返回给浏览器。
     *
     * @param project 项目。
     * @param task 评测父任务。
     * @param sut 被测版本。
     * @param offset 跳过条数。
     * @param size 页大小。
     * @return 断点 JSON。
     */
    public List<String> observations(String project, String task, String sut, long offset, int size) {
        return jdbc.query("SELECT result.result_json::text " + TARGET
                        + " ORDER BY result.sample_id LIMIT :size OFFSET :offset",
                scope(project, task, sut, null).addValue("size", size).addValue("offset", offset),
                (row, index) -> row.getString(1));
    }

    /**
     * 对本页每个当前答案指纹仅取最新一条意见，排序与单题历史相同。
     *
     * @param project 项目。
     * @param task 评测父任务。
     * @param sut 被测版本。
     * @param answers 题号到当前答案指纹的映射。
     * @return 已复核题号到结论的映射。
     */
    public Map<String, String> latest(String project, String task, String sut, Map<String, String> answers) {
        if (answers.isEmpty()) {
            return Map.of();
        }
        var params = scope(project, task, sut, null).addValue("samples", answers.keySet())
                .addValue("fingerprints", answers.values());
        return jdbc.query("""
                SELECT DISTINCT ON (sample_id, answer_fingerprint) sample_id, answer_fingerprint, verdict
                FROM answer_reviews
                WHERE project_id = :project AND task_id = :task AND target_id = :sut
                    AND sample_id IN (:samples) AND answer_fingerprint IN (:fingerprints)
                ORDER BY sample_id, answer_fingerprint, id DESC
                """, params, rows -> {
            var verdicts = new HashMap<String, String>();
            while (rows.next()) {
                String sample = rows.getString("sample_id");
                if (rows.getString("answer_fingerprint").equals(answers.get(sample))) {
                    verdicts.put(sample, rows.getString("verdict"));
                }
            }
            return verdicts;
        });
    }

    /**
     * 读取已登记的当前样本断点。
     *
     * @param project 项目。
     * @param task 父任务。
     * @param sut 被测版本。
     * @param sample 样本。
     * @return 内部断点内容，不直接对外返回。
     */
    public String observation(String project, String task, String sut, String sample) {
        return jdbc.query("SELECT result.result_json::text " + OBSERVATION, scope(project, task, sut, sample),
                (row, index) -> row.getString(1)).stream().findFirst()
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "该版本没有此样本的评测结果"));
    }

    /**
     * 按完整范围读取复核历史。
     *
     * @param project 项目。
     * @param task 父任务。
     * @param sut 被测版本。
     * @param sample 样本。
     * @param fingerprint 当前答案指纹。
     * @return 最新意见在前的记录。
     */
    public List<AnswerReviewVO> history(String project, String task, String sut, String sample, String fingerprint) {
        return jdbc.query("""
                SELECT reviewer_id, verdict, contains_facts, comment, reviewed_at FROM answer_reviews
                WHERE project_id = :project AND task_id = :task AND target_id = :sut
                  AND sample_id = :sample AND answer_fingerprint = :fingerprint ORDER BY id DESC
                """, scope(project, task, sut, sample).addValue("fingerprint", fingerprint),
                (row, index) -> new AnswerReviewVO(row.getString("reviewer_id"), row.getString("verdict"),
                        row.getObject("contains_facts", Boolean.class), row.getString("comment"),
                        row.getObject("reviewed_at", OffsetDateTime.class)));
    }

    /**
     * 写入时再次比对断点代次，避免检查和写入之间的重跑覆盖。重复请求必须与原意见完全相同。
     *
     * @param project 项目。
     * @param task 父任务。
     * @param sut 被测版本。
     * @param sample 样本。
     * @param revision 已核对的断点代次。
     * @param reviewer 登录身份。
     * @param key 请求幂等键。
     * @param review 复核意见。
     */
    public void append(String project, String task, String sut, String sample, int revision, String reviewer,
            UUID key, AnswerReviewRequest review) {
        var params = scope(project, task, sut, sample).addValue("revision", revision)
                .addValue("reviewer", reviewer).addValue("key", key)
                .addValue("fingerprint", review.getAnswerFingerprint()).addValue("verdict", review.getVerdict())
                .addValue("facts", review.getContainsFacts()).addValue("comment", review.getComment().strip());
        int inserted = jdbc.update("""
                INSERT INTO answer_reviews (project_id, task_id, target_id, sample_id, answer_fingerprint,
                    reviewer_id, request_id, verdict, contains_facts, comment)
                SELECT :project, :task, :sut, :sample, :fingerprint, :reviewer, :key, :verdict, :facts, :comment
                """ + OBSERVATION + """
                  AND result.revision = :revision FOR SHARE OF result
                ON CONFLICT (project_id, reviewer_id, request_id) DO NOTHING
                """, params);
        if (inserted == 0 && !Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM answer_reviews
                    WHERE project_id = :project AND task_id = :task AND target_id = :sut AND sample_id = :sample
                      AND answer_fingerprint = :fingerprint AND reviewer_id = :reviewer AND request_id = :key
                      AND verdict = :verdict AND contains_facts IS NOT DISTINCT FROM :facts AND comment = :comment)
                """, params, Boolean.class))) {
            throw new HubException(ErrorCode.CONFLICT, "评测结果已更新或复核请求重复，请重新加载证据");
        }
    }

    /**
     * 绑定复核范围。
     *
     * @param project 项目。
     * @param task 父任务。
     * @param sut 被测版本。
     * @param sample 样本。
     * @return 预编译参数。
     */
    private MapSqlParameterSource scope(String project, String task, String sut, String sample) {
        return new MapSqlParameterSource().addValue("project", project).addValue("task", task)
                .addValue("sut", sut).addValue("sample", sample);
    }
}
