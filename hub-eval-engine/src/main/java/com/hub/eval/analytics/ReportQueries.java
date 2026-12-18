package com.hub.eval.analytics;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;

/** 评测报告统一从已按项目、任务、被测版本和样本去重的最新修订读取。 */
@Repository
@Profile("middleware")
@ConditionalOnProperty(prefix = "hub.analytics", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class ReportQueries {

    /** 用排序键先裁剪无关块；FINAL 仍负责排除同一样本的较旧修订。 */
    private static final String SCOPE = """
            FROM eval_sample_results FINAL
            PREWHERE project_id = {project:String} AND eval_task_id IN splitByChar(',', {tasks:String})
            """;

    /** 优先读取展示值，保留结构化响应，节选由展示层明确标注。 */
    private static final String DISPLAY = """
            leftUTF8(coalesce(
                nullIf(JSONExtractString(prediction_json, 'output', 'text'), ''),
                nullIf(JSONExtractString(prediction_json, 'output', 'answer'), ''),
                nullIf(JSONExtractString(prediction_json, 'output', 'value'), ''),
                nullIf(JSONExtractString(prediction_json, 'output', 'content'), ''),
                nullIf(JSONExtractRaw(prediction_json, 'output'), ''), ''), 8193)
            """;

    /** 兼容未部署物化列的明细库，通过一次解析取得相同观测。 */
    private static final String LEGACY_OBSERVATION = """
            tuple(notEmpty(prediction_json), JSONExtract(prediction_json, concat(
                'Tuple(tpotMs Nullable(Float64), reporting Tuple(cacheHit Nullable(UInt8), ',
                'billedInputTokens Nullable(UInt64), billedOutputTokens Nullable(UInt64), ',
                'cost Nullable(Decimal(38, 18)), currency String))'
            )))
            """;

    /** 归因对同一项目作用域只评估最新行。 */
    private static final String BADCASES = """
            WITH observations AS (
                SELECT eval_task_id, target_id, sample_id, ifNull(error_code, '') AS failure,
                    if(empty(scores), NULL, arrayMin(mapValues(scores))) AS low_score,
                    __answer__ AS answer,
                    lowerUTF8(arrayStringConcat(mapValues(reasons), ' ')) AS explanation,
                    mapContains(scores, 'hub.metric.json-schema') AND scores['hub.metric.json-schema'] < 1 AS malformed,
                    arrayExists(value -> value = 'EVALUATOR_FAILED' OR startsWith(value, 'METRIC_'), mapValues(reasons)) AS evaluation_failed,
                """ + DISPLAY + """
                    AS prediction
                """ + SCOPE + """
            ), classified AS (
                SELECT *, multiIf(
                    malformed OR position(failure, 'FORMAT') > 0 OR position(failure, 'INVALID_RESPONSE') > 0,
                    'FORMAT_ERROR',
                    notEmpty(failure), 'PREDICTION_FAILURE',
                    evaluation_failed, 'EVALUATOR_FAILURE',
                    (position(answer, 'i cannot') > 0 OR position(answer, '无法回答') > 0
                     OR position(answer, '不能回答') > 0 OR position(answer, 'as an ai') > 0), 'REFUSAL',
                    (position(explanation, '幻觉') > 0 OR position(explanation, 'unsupported') > 0
                     OR position(explanation, '无依据') > 0), 'UNSUPPORTED_CLAIM',
                    (position(explanation, '工具参数') > 0 OR position(explanation, 'tool argument') > 0),
                    'TOOL_ARGUMENT',
                    'LOW_SCORE') AS category
                FROM observations
                WHERE notEmpty(failure) OR evaluation_failed OR low_score < {threshold:Float64}
            )
            """;

    /** 比较稳定样本标识与实际输入指纹，拒绝将不同内容强行配对。 */
    private static final String COMPARE = """
            WITH latest AS (
                SELECT eval_task_id, sample_id, sample_hash,
                    if(mapContains(scores, {metric:String}), scores[{metric:String}], NULL) AS score,
                """ + DISPLAY + """
                    AS prediction
                """ + SCOPE + """
            ), baseline AS (
                SELECT sample_id, sample_hash, score, prediction, 1 AS seen
                FROM latest WHERE eval_task_id = {baseline:String}
            ), candidate AS (
                SELECT sample_id, sample_hash, score, prediction, 1 AS seen
                FROM latest WHERE eval_task_id = {candidate:String}
            ), pairs AS (
                SELECT if(b.seen = 1, b.sample_id, c.sample_id) AS sample_id,
                    b.seen = 1 AS has_baseline, c.seen = 1 AS has_candidate,
                    b.score AS baseline_score, c.score AS candidate_score,
                    b.prediction AS baseline_prediction, c.prediction AS candidate_prediction,
                    c.score - b.score AS delta
                FROM baseline b FULL OUTER JOIN candidate c
                  ON b.sample_id = c.sample_id AND b.sample_hash = c.sample_hash
            )
            """;

    /** 完整样本集上的同一套件排行指标。 */
    private static final String RANKS = """
            WITH observations AS (
                SELECT target_id, eval_task_id, dataset_version_id, sample_id, scores, observed_at,
                    tupleElement(tupleElement(__observation__, 2), 'reporting') AS billing,
                    tupleElement(billing, 'cacheHit') AS cache_hit,
                    tupleElement(billing, 'cost') AS cost,
                    tupleElement(billing, 'currency') AS billed_currency
                """ + SCOPE + """
            ), runs AS (
                SELECT eval_task_id, target_id, max(observed_at) AS evaluated_at,
                    count() AS sample_count, count(cache_hit) AS cached_observations, countIf(cache_hit = 1) AS hits,
                    countIf(hasAll(mapKeys(scores), splitByChar(',', {metrics:String}))) AS scored_samples,
                    hex(groupBitXor(cityHash64(dataset_version_id, sample_id))) AS sample_fingerprint,
                    avg(arrayAvg(arrayMap(metric -> scores[metric], splitByChar(',', {metrics:String})))) AS score,
                    if(count(cost) = count() AND uniqExact(billed_currency) = 1, sumOrNull(cost), NULL) AS total_cost,
                    if(uniqExact(billed_currency) = 1, any(billed_currency), '') AS currency
                FROM observations
                GROUP BY eval_task_id, target_id
                HAVING sample_count = {expected:UInt64} AND scored_samples = sample_count
            ), latest AS (
                SELECT *,
                    if(total_cost > 0 AND currency = {currency:String} AND cached_observations = sample_count
                        AND hits = 0, score / toFloat64(total_cost), NULL) AS efficiency
                FROM runs ORDER BY evaluated_at DESC, eval_task_id DESC
                LIMIT 1 BY target_id
            )
            """;

    /** 受控分析客户端。 */
    private final ClickHouseClient clickHouse;

    /** ClickHouse JSONEachRow 解码器。 */
    private final ObjectMapper json;

    /**
     * 查询延迟、Token、缓存和真实计价观测。
     *
     * @param project 项目。
     * @param tasks 已授权的子任务。
     * @return 各被测版本观测。
     */
    public List<JsonNode> engineering(String project, List<String> tasks) {
        String observation = clickHouse.hasStoredReportObservation() ? "report_observation" : LEGACY_OBSERVATION;
        return rows("""
                WITH observations AS (
                    SELECT eval_task_id, target_id, latency_ms, ttft_ms,
                """ + observation + " AS observation\n" + SCOPE + """
                ), usage AS (
                    SELECT eval_task_id, target_id, latency_ms, ttft_ms,
                        tupleElement(observation, 1) AS success,
                        tupleElement(tupleElement(observation, 2), 'tpotMs') AS sample_tpot,
                        tupleElement(tupleElement(observation, 2), 'reporting') AS billing,
                        tupleElement(billing, 'cacheHit') AS cache_hit,
                        tupleElement(billing, 'billedInputTokens') AS billed_in,
                        tupleElement(billing, 'billedOutputTokens') AS billed_out,
                        tupleElement(billing, 'cost') AS cost,
                        tupleElement(billing, 'currency') AS billed_currency
                    FROM observations
                ) SELECT eval_task_id, target_id, avgOrNull(ttft_ms) AS ttft, avgOrNull(sample_tpot) AS tpot,
                    if(count(latency_ms) > 0, quantilesTDigest(0.95, 0.99)(latency_ms)[1], NULL) AS p95,
                    if(count(latency_ms) > 0, quantilesTDigest(0.95, 0.99)(latency_ms)[2], NULL) AS p99,
                    if(count() = count(billed_in), sumOrNull(billed_in), NULL) AS input_tokens,
                    if(count() = count(billed_out), sumOrNull(billed_out), NULL) AS output_tokens,
                    count() AS observation_count, count(ttft_ms) AS ttft_count,
                    count(sample_tpot) AS tpot_count, count(latency_ms) AS latency_count,
                    count(cache_hit) AS cached_observations, countIf(cache_hit = 1) AS hits,
                    if(count() = count(cost) AND uniqExactIf(billed_currency, isNotNull(cost)) = 1,
                        sumOrNull(cost), NULL) AS total_cost,
                    anyIf(billed_currency, isNotNull(cost)) AS currency,
                    countIf(success) AS predictions
                FROM usage GROUP BY eval_task_id, target_id ORDER BY target_id
                """, scope(project, tasks));
    }

    /**
     * 查询每个被测版本和指标的均值、样本数及样本标准差。
     *
     * @param project 项目。
     * @param tasks 已授权子任务。
     * @return 去重后的指标统计。
     */
    public List<JsonNode> metrics(String project, List<String> tasks) {
        return rows("""
                WITH latest AS (SELECT eval_task_id, target_id, mapKeys(scores) AS score_keys, mapValues(scores) AS score_values
                """ + SCOPE + """
                ) SELECT eval_task_id, target_id, metric, avg(score) AS value, count() AS size,
                    stddevSampStable(score) AS deviation,
                    if(count() <= 5000, arraySort(groupArray(5000)(score)), []) AS observations
                FROM latest ARRAY JOIN score_keys AS metric, score_values AS score
                GROUP BY eval_task_id, target_id, metric
                ORDER BY metric, target_id, eval_task_id
                """, scope(project, tasks));
    }

    /**
     * 逐行输出已完成任务的完整结构化原始预测和评分。
     *
     * @param project 已授权项目。
     * @param tasks 已核对的推理子任务。
     * @param output 附件输出流。
     * @throws IOException 读写流失败或客户端断开。
     */
    public void exportDetails(String project, List<String> tasks, OutputStream output) throws IOException {
        String sql = """
                SELECT sample_id AS sampleId, sample_hash AS sampleHash, target_id AS sutId,
                    dataset_version_id AS datasetVersionId, split, prediction_json AS storedPrediction,
                    scores, raw_scores AS rawScores, passed, reasons, error_code AS errorCode, error_message AS errorMessage
                """ + SCOPE + """
                ORDER BY project_id, eval_task_id, target_id, sample_id FORMAT JSONEachRow
                """;
        try (var input = new BufferedReader(new InputStreamReader(
                clickHouse.stream(sql, scope(project, tasks)), StandardCharsets.UTF_8))) {
            String line;
            while ((line = input.readLine()) != null) {
                var detail = json.readValue(line, ObjectNode.class);
                var stored = detail.remove("storedPrediction").asText();
                detail.set("prediction", stored.isEmpty() ? json.nullNode() : json.readTree(stored));
                output.write(json.writeValueAsBytes(detail));
                output.write('\n');
            }
        }
    }

    /**
     * 查询同口径比较的整批摘要。
     *
     * @param params 已验证的同套件查询参数。
     * @return 整体比较统计。
     */
    public JsonNode diffCounts(Map<String, String> params) {
        return rows(COMPARE + """
                SELECT countIf(delta > 0.000000001) AS improved,
                    countIf(abs(delta) <= 0.000000001) AS unchanged,
                    countIf(delta < -0.000000001) AS regressed,
                    countIf(has_baseline AND NOT has_candidate) AS baseline_only,
                    countIf(has_candidate AND NOT has_baseline) AS candidate_only,
                    countIf(has_baseline AND has_candidate AND isNull(delta)) AS unscored,
                    countIf(isNotNull(delta)) AS paired_count,
                    avgIf(delta, isNotNull(delta)) AS diff_mean,
                    stddevSampStableIf(delta, isNotNull(delta)) AS diff_deviation,
                    countIf(isNotNull(delta) AND (baseline_score NOT IN (0,1) OR candidate_score NOT IN (0,1))) AS continuous,
                    if(countIf(isNotNull(delta)) <= 5000, arraySort(groupArray(5000)(delta)), []) AS differences
                FROM pairs
                """, params).getFirst();
    }

    /**
     * 查询同口径比较的指定页。
     *
     * @param params 同套件及分页参数。
     * @return 最差变化优先的样本。
     */
    public List<JsonNode> diffPage(Map<String, String> params) {
        return rows(COMPARE + """
                SELECT sample_id, baseline_score, candidate_score, baseline_prediction, candidate_prediction, delta
                FROM pairs WHERE isNotNull(delta)
                ORDER BY delta, sample_id LIMIT {size:UInt32} OFFSET {offset:UInt64}
                """, params);
    }

    /**
     * 按错误标签统计最新预测难例。
     *
     * @param params 项目任务及筛选阈值。
     * @return 错误簇和计数。
     */
    public List<JsonNode> clusters(Map<String, String> params) {
        return rows(BADCASES + "SELECT category, count() AS total FROM classified GROUP BY category ORDER BY category", params);
    }

    /**
     * 返回难例当前页或定向回流样本的所有候选行。
     *
     * @param params 项目、任务及分页或样本过滤条件。
     * @param selected 是否只查询选择的样本。
     * @return 最新难例。
     */
    public List<JsonNode> badcases(Map<String, String> params, boolean selected) {
        String sql = selected ? """
                SELECT eval_task_id, target_id, sample_id, failure, low_score, category, prediction FROM classified
                WHERE has(JSONExtract(base64Decode({samples:String}), 'Array(String)'), sample_id)
                ORDER BY sample_id, target_id
                """ : """
                SELECT eval_task_id, target_id, sample_id, failure, low_score, category, prediction FROM classified
                WHERE {category:String} = '' OR category = {category:String}
                ORDER BY sample_id, target_id LIMIT {size:UInt32} OFFSET {offset:UInt64}
                """;
        return rows(BADCASES + sql, params);
    }

    /**
     * 查询单套件的最新完整评测排名。
     *
     * @param params 授权范围、固定指标和分页。
     * @return 排名当前页和完整记录数。
     */
    public List<JsonNode> leaderboard(Map<String, String> params) {
        return rows(RANKS + """
                SELECT *, count() OVER () AS total, row_number() OVER rank_order AS rank
                FROM latest
                WINDOW rank_order AS (
                    ORDER BY if({order:String} = 'efficiency', efficiency, score) DESC NULLS LAST, target_id
                )
                ORDER BY rank LIMIT {size:UInt32} OFFSET {offset:UInt64}
                """, params);
    }

    /**
     * 取得分页越过末页时的实际总数。
     *
     * @param params 授权范围及筛选。
     * @return 排名总数。
     */
    public long leaderboardCount(Map<String, String> params) {
        return rows(RANKS + """
                SELECT count() AS total FROM latest
                """, params).getFirst().path("total").asLong();
    }

    /**
     * 构造查询固定作用域。
     *
     * @param project 项目。
     * @param tasks 子任务。
     * @return 类型化绑定值。
     */
    public static Map<String, String> scope(String project, List<String> tasks) {
        return Map.of("project", project, "tasks", String.join(",", tasks));
    }

    /**
     * 解码受控结果，错误不回显 SQL 或正文。
     *
     * @param sql 静态 SQL。
     * @param params 参数值。
     * @return 真实结果行。
     */
    private List<JsonNode> rows(String sql, Map<String, String> params) {
        if (sql.contains("__observation__")) {
            sql = sql.replace("__observation__", clickHouse.hasStoredReportObservation()
                    ? "report_observation" : LEGACY_OBSERVATION);
        }
        if (sql.contains("__answer__")) {
            String answer = "lowerUTF8(JSONExtractString(prediction_json, 'output', 'text'))";
            if (clickHouse.hasStoredReportObservation()) {
                answer = clickHouse.hasStoredReportAnswer() ? "report_answer"
                        : "if(report_observation.present = 1, " + answer + ", '')";
            }
            sql = sql.replace("__answer__", answer);
        }
        try {
            return clickHouse.execute(sql + "\nFORMAT JSONEachRow", params).lines()
                    .filter(line -> !line.isBlank())
                    .map(this::read)
                    .toList();
        } catch (IllegalStateException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "评测分析查询暂不可用");
        }
    }

    /**
     * 读取单个分析结果。
     *
     * @param line JSONEachRow 文本。
     * @return 真实记录。
     */
    private JsonNode read(String line) {
        try {
            return json.readTree(line);
        } catch (JsonProcessingException exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "评测分析结果不可读");
        }
    }

    /**
     * 每个标签按目标和指标独立聚合；同一行内重复标签只计一次。
     *
     * @param project 已授权项目。
     * @param tasks 推理任务。
     * @return 分片统计。
     */
    public List<JsonNode> slices(String project, List<String> tasks) {
        return rows("""
                WITH tagged AS (
                    SELECT target_id, scores, arrayJoin(arrayDistinct(
                        JSONExtract(prediction_json, 'sampleTags', 'Array(String)'))) AS tag
                """ + SCOPE + """
                ) SELECT target_id, tag, metric, avg(score) AS value, count() AS size,
                    stddevSampStable(score) AS deviation,
                    if(count() <= 5000, arraySort(groupArray(5000)(score)), []) AS observations
                FROM tagged ARRAY JOIN mapKeys(scores) AS metric, mapValues(scores) AS score
                GROUP BY target_id, tag, metric ORDER BY target_id, tag, metric
                """, scope(project, tasks));
    }
}
