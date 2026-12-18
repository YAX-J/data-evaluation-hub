package com.hub.eval.gate;

import com.hub.eval.report.StatisticalTests;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.gate.GateEvidence;
import com.hub.core.dto.gate.GateRuleConfig;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.eval.analytics.ClickHouseClient;
import com.hub.eval.analytics.ReportQueries;
import com.hub.eval.report.ReportPricing;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** 在最新样本修订上采集原始评分与完整红线证据。 */
@Repository
@Profile("middleware")
@ConditionalOnProperty(prefix = "hub.analytics", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class GateAnalytics {

    /** 报告提供的低值优先工程指标。 */
    public static final Set<String> ENGINEERING = Set.of("ttft", "tpot", "p95", "p99", "cost_per_prediction");

    /** 红线逐样本检查包含缺失评分、评判失败和配置阈值。 */
    private static final String RAW = """
            WITH latest AS (
                SELECT sample_id, raw_scores, passed, JSONExtract(prediction_json, 'sampleTags', 'Array(String)') AS tags
                FROM eval_sample_results FINAL
                WHERE project_id = {project:String} AND eval_task_id = {task:String} AND target_id = {target:String}
            ), per_rule AS (
                SELECT sample_id, rule.rule_index AS rule_index, raw_scores[rule.metric] AS raw_value,
                    (rule.tag = '' OR has(tags, rule.tag)) AS selected,
                    mapContains(raw_scores, rule.metric) AS measured,
                    (NOT measured OR passed[rule.metric] != 1 OR NOT multiIf(
                        rule.operator = 'GTE', raw_value >= rule.threshold,
                        rule.operator = 'LTE', raw_value <= rule.threshold,
                        raw_value = rule.threshold)) AS violated
                FROM latest ARRAY JOIN JSONExtract(base64Decode({rules:String}),
                    'Array(Tuple(rule_index UInt32, metric String, operator String, threshold Float64, tag String))') AS rule
            )
            SELECT rule_index, count() AS observed, countIf(selected) AS selected_count,
                countIf(selected AND measured) AS measured_count,
                sumKahanIf(raw_value, selected AND measured) / nullIf(measured_count, 0) AS value,
                countIf(selected AND violated) AS violations,
                groupArraySortedIf(5)(sample_id, selected AND violated) AS sample_ids
            FROM per_rule GROUP BY rule_index FORMAT JSONEachRow
            """;

    /** 分析库查询入口。 */
    private final ClickHouseClient clickHouse;

    /** 工程指标口径复用 D10。 */
    private final ReportQueries reports;

    /** 类型化规则绑定及响应解码。 */
    private final ObjectMapper json;

    /** 成本比较使用相同部署币种。 */
    private final ReportPricing.Properties pricing;

    /**
     * 查询同一实际子任务及版本的全部门禁规则观测。
     *
     * @param project 项目。
     * @param child 控制面子任务。
     * @param target 当前被测登记。
     * @param expected 控制面确认处理的样本数。
     * @param rules 顺序固定的策略规则。
     * @return 按序号的观测。
     */
    public Map<Integer, GateEvidence> find(
            String project, String child, String target, long expected, List<GateRuleConfig> rules) {
        var observed = new LinkedHashMap<Integer, GateEvidence>();
        var raw = new ArrayList<Map<String, Object>>();
        for (int index = 0; index < rules.size(); index++) {
            var rule = rules.get(index);
            if (!ENGINEERING.contains(rule.getMetric())) {
                raw.add(Map.of("rule_index", index, "metric", rule.getMetric(), "operator", rule.getOperator().name(),
                        "threshold", rule.getThreshold(), "tag", rule.getSliceTag() == null ? "" : rule.getSliceTag()));
            }
        }
        if (!raw.isEmpty()) {
            readRaw(project, child, target, expected, raw, observed);
        }
        if (raw.size() < rules.size()) {
            var engineering = reports.engineering(project, List.of(child)).stream()
                    .filter(row -> target.equals(row.path("target_id").asText())).findFirst().orElse(null);
            if (engineering != null && engineering.path("predictions").asLong() == expected && expected > 0) {
                for (int index = 0; index < rules.size(); index++) {
                    String key = rules.get(index).getMetric();
                    if (ENGINEERING.contains(key) && complete(engineering, key, expected)) {
                        boolean cost = key.equals("cost_per_prediction");
                        var value = cost
                                ? engineering.path("total_cost") : engineering.path(key);
                        if (value.isNumber() && (!cost || pricing.getCurrency().equals(engineering.path("currency").asText()))) {
                            var amount = value.decimalValue();
                            if (cost) {
                                amount = amount.divide(BigDecimal.valueOf(expected), MathContext.DECIMAL64);
                            }
                            observed.put(index, new GateEvidence(amount, 0, List.of()));
                        }
                    }
                }
            }
        }
        return observed;
    }

    /**
     * 缺失缓存标记、命中过缓存或指定指标有缺测时拒绝使用聚合值。
     *
     * @param row 分析库聚合行。
     * @param metric 工程指标名。
     * @param expected 应有的全量预测数。
     * @return 是否全部来自本次调用并覆盖每个样本。
     */
    static boolean complete(JsonNode row, String metric, long expected) {
        String count = switch (metric) {
            case "ttft", "tpot" -> metric + "_count";
            case "p95", "p99" -> "latency_count";
            default -> "observation_count";
        };
        return expected > 0 && row.path("observation_count").asLong() == expected
                && row.path("cached_observations").asLong() == expected && row.path("hits").asLong(-1) == 0
                && row.path(count).asLong() == expected;
    }

    /**
     * 以原始评分逐样本检查，并核对控制面样本计数。
     *
     * @param project 项目。
     * @param child 子任务。
     * @param target 被测版本。
     * @param expected 应有样本数。
     * @param rules 有效绑定规则。
     * @param result 观测输出。
     */
    private void readRaw(
            String project, String child, String target, long expected,
            List<Map<String, Object>> rules, Map<Integer, GateEvidence> result) {
        try {
            String param = Base64.getEncoder().encodeToString(json.writeValueAsBytes(rules));
            String rows = clickHouse.execute(RAW,
                    Map.of("project", project, "task", child, "target", target, "rules", param));
            for (String line : rows.lines().toList()) {
                JsonNode row = json.readTree(line);
                long count = row.path("observed").asLong();
                long measured = row.path("measured_count").asLong();
                var value = row.path("value");
                var sampleIds = new ArrayList<String>();
                row.path("sample_ids").forEach(id -> sampleIds.add(id.asText()));
                long invalid = row.path("violations").asLong() + Math.abs(expected - count);
                result.put(row.path("rule_index").asInt(), new GateEvidence(
                        measured > 0 && measured == row.path("selected_count").asLong(expected)
                                && count == expected && value.isNumber()
                                ? value.decimalValue() : null,
                        invalid, List.copyOf(sampleIds)));
            }
        } catch (JsonProcessingException | IllegalStateException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "门禁分析结果暂不可用");
        }
    }

    /**
     * 使用与门禁相同的原始分和标签，按题目和输入指纹配对。
     *
     * @param project 项目。
     * @param current 候选子任务。
     * @param baseline 基线子任务。
     * @param rule 评分规则。
     * @return 双侧概率，证据不完整时为空。
     */
    public Double probability(String project, String current, String baseline, GateRuleConfig rule) {
        String result = clickHouse.execute("""
                WITH paired AS (
                    SELECT sample_id, sample_hash, count() AS n,
                        anyIf(raw_scores[{metric:String}], eval_task_id = {candidate:String}) AS x,
                        anyIf(raw_scores[{metric:String}], eval_task_id = {baseline:String}) AS y
                    FROM eval_sample_results FINAL
                    WHERE project_id = {project:String} AND eval_task_id IN ({candidate:String}, {baseline:String})
                      AND mapContains(raw_scores, {metric:String})
                      AND ({tag:String} = '' OR has(JSONExtract(prediction_json, 'sampleTags', 'Array(String)'), {tag:String}))
                    GROUP BY sample_id, sample_hash
                )
                SELECT countIf(n != 2) AS missing, count() AS paired_count,
                    countIf(x - y > 0) AS improved, countIf(x - y < 0) AS regressed,
                    avg(x - y) AS diff_mean, stddevSampStable(x - y) AS diff_deviation,
                    if(count() <= 5000, arraySort(groupArray(5000)(x - y)), []) AS differences,
                    countIf(x NOT IN (0,1) OR y NOT IN (0,1)) AS continuous FROM paired FORMAT JSONEachRow
                """, Map.of("project", project, "candidate", current, "baseline", baseline,
                "metric", rule.getMetric(), "tag", rule.getSliceTag() == null ? "" : rule.getSliceTag()));
        try {
            var row = json.readTree(result);
            return row.path("missing").asLong(1) == 0
                    ? StatisticalTests.paired(row, current + baseline + rule.getMetric()).getPValue() : null;
        } catch (JsonProcessingException invalid) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "无法读取配对观测");
        }
    }
}
