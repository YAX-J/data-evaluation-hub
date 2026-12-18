package com.hub.eval.mapper.gate;

import com.hub.core.enums.BaselineMode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.gate.GateConfigurationRequest;
import com.hub.core.dto.gate.GateRuleConfig;
import com.hub.core.enums.BaselineMissingBehavior;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.GateStatus;
import com.hub.core.exception.HubException;
import com.hub.core.vo.common.PageVO;
import com.hub.core.vo.gate.GateAuditVO;
import com.hub.core.vo.gate.GateSummaryVO;
import com.hub.core.vo.gate.GateConfigurationVO;
import com.hub.core.vo.gate.GateRuleResult;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** 按项目维护门禁策略、不可变执行记录和独立回写收据。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class GateStore {

    /** 门禁数据由评测服务独占。 */
    private final NamedParameterJdbcTemplate jdbc;

    /** 安全恢复策略与固定审计。 */
    private final ObjectMapper json;

    /**
     * 分页读取本项目策略。
     *
     * @param project 项目。
     * @param search 名称搜索。
     * @param page 页码。
     * @param size 页大小。
     * @return 当前页。
     */
    public PageVO<GateConfigurationVO> policies(String project, String search, int page, int size) {
        var params = Map.of("project", project, "search", search, "size", size, "offset", (page - 1L) * size);
        String filter = " WHERE project_id = :project AND strpos(lower(name), lower(:search)) > 0";
        var items = jdbc.query("SELECT * FROM gate_policies" + filter
                + " ORDER BY updated_at DESC, policy_id LIMIT :size OFFSET :offset", params, this::policyRow);
        Long total = jdbc.queryForObject("SELECT count(*) FROM gate_policies" + filter, params, Long.class);
        return new PageVO<>(items, total, page, size);
    }

    /**
     * 读取项目固定策略标识的当前配置。
     *
     * @param project 项目。
     * @param id 策略标识。
     * @return 当前配置。
     */
    public GateConfigurationVO policy(String project, String id) {
        return jdbc.query("""
                SELECT * FROM gate_policies WHERE project_id = :project AND policy_id = :id
                """, Map.of("project", project, "id", id), this::policyRow).stream().findFirst()
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "门禁策略不存在"));
    }

    /**
     * 创建或更新同一套件的策略，已写审计保留执行时配置。
     *
     * @param project 项目。
     * @param id 策略标识。
     * @param request 当前配置。
     * @param create 是否新建。
     * @return 保存后的配置。
     */
    @Transactional
    public GateConfigurationVO save(String project, String id, GateConfigurationRequest request, boolean create) {
        var values = new MapSqlParameterSource("project", project)
                .addValue("id", id)
                .addValue("name", request.getName())
                .addValue("suite", request.getSuiteId())
                .addValue("mode", request.getBaselineMode().name())
                .addValue("baseline", request.getBaselineTaskId())
                .addValue("baselineSut", request.getBaselineSutId())
                .addValue("behavior", request.getBaselineMissingBehavior().name())
                .addValue("rules", encode(request.getRules()))
                .addValue("enabled", request.isEnabled());
        String sql = create ? """
                INSERT INTO gate_policies(policy_id, project_id, suite_id, name, baseline_task_id, baseline_sut_id,
                    baseline_missing_behavior, rules, enabled, baseline_mode)
                VALUES (:id, :project, :suite, :name, :baseline, :baselineSut, :behavior, CAST(:rules AS jsonb), :enabled, :mode)
                """ : """
                UPDATE gate_policies SET baseline_mode = :mode, name = :name, baseline_task_id = :baseline, baseline_sut_id = :baselineSut,
                    baseline_missing_behavior = :behavior, rules = CAST(:rules AS jsonb), enabled = :enabled,
                    updated_at = clock_timestamp()
                WHERE project_id = :project AND policy_id = :id AND suite_id = :suite
                """;
        if (jdbc.update(sql, values) != 1) {
            throw new HubException(ErrorCode.CONFLICT, "门禁策略须保留原套件");
        }
        return policy(project, id);
    }

    /**
     * 查询相同主体、项目、策略与请求键的历史判定。
     *
     * @param project 项目。
     * @param id 策略标识。
     * @param actor 已认证主体。
     * @param key 幂等键。
     * @param hash 固定审计输入指纹。
     * @return 存在时返回不可变判定。
     */
    public Optional<GateAuditVO> replay(String project, String id, String actor, String key, String hash) {
        return jdbc.query("""
                SELECT * FROM gate_executions WHERE project_id = :project AND policy_id = :id
                    AND requested_by = :actor AND idempotency_key = :key
                """, Map.of("project", project, "id", id, "actor", actor, "key", key), (row, index) -> {
                    if (!hash.equals(row.getString("request_hash"))) {
                        throw new HubException(ErrorCode.CONFLICT, "门禁幂等键已关联不同请求");
                    }
                    return auditRow(row, index);
                }).stream().findFirst();
    }

    /**
     * 使用唯一键原子写入执行快照，重试读取先提交的真实判定。
     *
     * @param project 项目。
     * @param actor 已认证主体。
     * @param key 幂等键。
     * @param hash 请求指纹。
     * @param policy 执行时策略。
     * @param audit 待写执行记录。
     * @return 持久化后的执行记录。
     */
    @Transactional
    public GateAuditVO append(
            String project, String actor, String key, String hash, GateConfigurationVO policy, GateAuditVO audit) {
        var params = new MapSqlParameterSource("project", project)
                .addValue("actor", actor).addValue("key", key).addValue("hash", hash)
                .addValue("id", audit.getId()).addValue("policy", audit.getPolicyId())
                .addValue("task", audit.getTaskId()).addValue("suite", policy.getSuiteId())
                .addValue("sut", audit.getSutId()).addValue("status", audit.getStatus().name())
                .addValue("snapshot", encode(policy)).addValue("reasons", encode(audit.getReasons()))
                .addValue("results", encode(audit.getRuleResults())).addValue("badcases", encode(audit.getBadcaseSampleIds()))
                .addValue("commit", audit.getCommitSha()).addValue("mr", audit.getMrId())
                .addValue("pipeline", audit.getPipelineUrl());
        jdbc.update("""
                INSERT INTO gate_executions(execution_id, project_id, policy_id, task_id, suite_id, requested_by,
                    idempotency_key, request_hash, status, policy_snapshot, reasons, rule_results,
                    commit_sha, mr_id, pipeline_url, candidate_sut_id, badcase_sample_ids)
                VALUES (:id, :project, :policy, :task, :suite, :actor, :key, :hash, :status, CAST(:snapshot AS jsonb),
                    CAST(:reasons AS jsonb), CAST(:results AS jsonb), :commit, :mr, :pipeline, :sut, CAST(:badcases AS jsonb))
                ON CONFLICT (project_id, requested_by, policy_id, idempotency_key) DO NOTHING
                """, params);
        return replay(project, audit.getPolicyId(), actor, key, hash).orElseThrow();
    }

    /**
     * 分页读取本项目不可变判定。
     *
     * @param project 项目。
     * @param page 页码。
     * @param size 页大小。
     * @return 当前页。
     */
    public PageVO<GateAuditVO> audits(String project, int page, int size) {
        var params = Map.of("project", project, "size", size, "offset", (page - 1L) * size);
        var items = jdbc.query("""
                SELECT * FROM gate_executions WHERE project_id = :project
                ORDER BY evaluated_at DESC, execution_id LIMIT :size OFFSET :offset
                """, params, this::auditRow);
        Long total = jdbc.queryForObject("SELECT count(*) FROM gate_executions WHERE project_id = :project",
                params, Long.class);
        return new PageVO<>(items, total, page, size);
    }

    /**
     * 聚合项目在 UTC 统计区间内的真实完成判定。
     *
     * @param project 项目。
     * @param from 包含该时刻。
     * @param to 排除该时刻。
     * @return 通过次数及总次数。
     */
    public GateSummaryVO summary(String project, OffsetDateTime from, OffsetDateTime to) {
        return jdbc.queryForObject("""
                SELECT count(*) FILTER (WHERE status = 'PASS') AS passed, count(*) AS total
                FROM gate_executions WHERE project_id = :project AND evaluated_at >= :from AND evaluated_at < :to
                """, Map.of("project", project, "from", from, "to", to),
                (row, index) -> new GateSummaryVO(row.getLong("passed"), row.getLong("total")));
    }

    /**
     * 读取项目内单条审计。
     *
     * @param project 项目。
     * @param id 执行标识。
     * @return 不可变判定。
     */
    public GateAuditVO audit(String project, String id) {
        return jdbc.query("""
                SELECT * FROM gate_executions WHERE project_id = :project AND execution_id = :id
                """, Map.of("project", project, "id", id), this::auditRow).stream().findFirst()
                .orElseThrow(() -> new HubException(ErrorCode.NOT_FOUND, "门禁审计不存在"));
    }

    /**
     * 多实例间串行处理一个审计的回写，失败可安全重试。
     *
     * @param audit 已持久化的项目审计。
     * @param target 并发回写需要共享的目标锁。
     * @param send 可检查远端幂等标记的实际回写。
     */
    @Transactional
    public void deliver(GateAuditVO audit, String target, Runnable send) {
        var id = Map.of("id", audit.getId());
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended('gate-comment:' || :target, 0))",
                Map.of("target", target), (row, index) -> Boolean.TRUE);
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM gate_comment_receipts WHERE execution_id = :id)
                """, id, Boolean.class))) {
            return;
        }
        send.run();
        jdbc.update("INSERT INTO gate_comment_receipts(execution_id) VALUES (:id)", id);
    }

    /**
     * 还原策略行。
     *
     * @param row 数据库行。
     * @param index 当前行号。
     * @return 当前策略。
     * @throws SQLException 数据库读取失败。
     */
    private GateConfigurationVO policyRow(ResultSet row, int index) throws SQLException {
        var policy = new GateConfigurationVO(row.getString("policy_id"), row.getString("name"), row.getString("suite_id"),
                row.getString("baseline_task_id"), row.getString("baseline_sut_id"),
                BaselineMissingBehavior.valueOf(row.getString("baseline_missing_behavior")),
                decode(row.getString("rules"), new TypeReference<List<GateRuleConfig>>() {}),
                row.getBoolean("enabled"), row.getObject("updated_at", OffsetDateTime.class));
        policy.setBaselineMode(BaselineMode.valueOf(row.getString("baseline_mode")));
        return policy;
    }

    /**
     * 还原审计行和执行时的基线引用。
     *
     * @param row 数据库行。
     * @param index 当前行号。
     * @return 真实执行审计。
     * @throws SQLException 数据库读取失败。
     */
    private GateAuditVO auditRow(ResultSet row, int index) throws SQLException {
        var snapshot = decode(row.getString("policy_snapshot"), new TypeReference<Map<String, Object>>() {});
        return new GateAuditVO(row.getString("execution_id"), row.getString("policy_id"), row.getString("task_id"),
                row.getString("candidate_sut_id"), (String) snapshot.get("baselineTaskId"),
                GateStatus.valueOf(row.getString("status")), row.getObject("evaluated_at", OffsetDateTime.class),
                decode(row.getString("reasons"), new TypeReference<List<String>>() {}),
                decode(row.getString("rule_results"), new TypeReference<List<GateRuleResult>>() {}),
                decode(row.getString("badcase_sample_ids"), new TypeReference<List<String>>() {}),
                row.getString("commit_sha"), row.getString("mr_id"), row.getString("pipeline_url"));
    }

    /**
     * 序列化已验证数据。
     *
     * @param data 内部数据。
     * @return JSON 文本。
     */
    private String encode(Object data) {
        try {
            return json.writeValueAsString(data);
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "门禁数据无法序列化");
        }
    }

    /**
     * 安全恢复数据库中的 JSON。
     *
     * @param raw 存储 JSON。
     * @param type 目标类型。
     * @param <T> 数据类型。
     * @return 还原结果。
     */
    private <T> T decode(String raw, TypeReference<T> type) {
        try {
            return json.readValue(raw, type);
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "已存门禁数据无法读取");
        }
    }

    /**
     * 只选候选创建前已放行的同项目、同套件全量发布评测。
     *
     * @param project 项目。
     * @param suite 套件。
     * @param before 候选创建时间。
     * @param performance 是否要求真实性能观测。
     * @return 放行任务与被测对象。
     */
    public Optional<Map.Entry<String, String>> lastPassed(String project, String suite,
            OffsetDateTime before, boolean performance) {
        return jdbc.query("""
                SELECT g.task_id, g.candidate_sut_id FROM gate_executions g
                JOIN eval_tasks t ON t.task_id = g.task_id AND t.project_id = g.project_id AND t.suite_id = g.suite_id
                WHERE g.project_id = :project AND g.suite_id = :suite AND g.status = 'PASS'
                  AND t.status = 'SUCCEEDED' AND t.created_at < :before AND g.evaluated_at < :before
                  AND t.config_snapshot->>'commitSha' = g.commit_sha AND g.candidate_sut_id IS NOT NULL
                  AND CAST(t.config_snapshot->>'samplingRate' AS numeric) = 1
                  AND (NOT :performance OR t.config_snapshot->>'performanceMode' = 'true')
                ORDER BY g.evaluated_at DESC, g.execution_id DESC LIMIT 1
                """, Map.of("project", project, "suite", suite, "before", before, "performance", performance),
                (row, index) -> Map.entry(row.getString(1), row.getString(2))).stream().findFirst();
    }
}
