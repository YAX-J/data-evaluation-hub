package com.hub.eval.analytics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import com.hub.core.dto.gate.GateRuleConfig;
import com.hub.core.enums.ComparisonOperator;
import com.hub.eval.gate.GateAnalytics;
import com.hub.eval.report.ReportPricing;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** 使用真实 ReplacingMergeTree 验证生产报告 SQL、类型化参数及最新修订语义。 */
@EnabledIfEnvironmentVariable(named = "HUB_IT_CLICKHOUSE_LOCAL", matches = ".+")
class ReportQueriesClickHouseIT extends ClickHouseLocalTest {

    /**
     * 验证覆盖修订、跨项目隔离、分页回归、错误归因和按套件限定的榜单。
     *
     * @throws Exception 查询或准备测试数据失败。
     */
    @Test
    void analyzesLatestProjectRows() throws Exception {
        Path repository = Path.of(System.getProperty("hub.repo-root", "..")).toAbsolutePath().normalize();
        String ddl = Files.readString(repository.resolve(
                "hub-eval-engine/src/main/resources/analytics/migration/V1__eval_sample_results.sql"));
        run(ddl, Map.of());
        String insert = """
                INSERT INTO eval_sample_results
                (project_id, eval_task_id, target_id, config_hash, sample_id, sample_hash, split,
                 prediction_json, scores, latency_ms, ttft_ms, event_month, observed_at, revision)
                VALUES
                """;
        run(insert + String.join(",\n", List.of(
                        row("project", "base", "target-a", "paired", 0.8, 10, 1),
                        row("project", "next", "target-b", "paired", 0.9, 20, 1),
                        row("project", "base", "target-a", "base-only", 0.9, 40, 1),
                        row("project", "next", "target-b", "next-only", 0.7, 60, 1),
                        row("foreign", "next", "target-b", "foreign", 0.1, 90, 5))), Map.of());
        run(insert + row("project", "next", "target-b", "paired", 0.3, 30, 3), Map.of());
        var client = mock(ClickHouseClient.class);
        when(client.execute(anyString(), anyMap())).thenAnswer(call -> run(call.getArgument(0), call.getArgument(1)));
        when(client.stream(anyString(), anyMap())).thenAnswer(call -> new ByteArrayInputStream(
                run(call.getArgument(0), call.getArgument(1)).getBytes(StandardCharsets.UTF_8)));
        var json = new ObjectMapper();
        var reports = new ReportQueries(client, json);
        var metrics = reports.metrics("project", List.of("next")).getFirst();
        assertEquals(2, metrics.path("size").asInt());
        assertEquals(0.5, metrics.path("value").asDouble(), 1e-9);
        assertEquals(2, metrics.path("observations").size());
        var slice = reports.slices("project", List.of("next")).getFirst();
        assertEquals("math", slice.path("tag").asText());
        assertEquals(2, slice.path("size").asInt());
        assertEquals(0.5, slice.path("value").asDouble(), 1e-9);
        var exported = new ByteArrayOutputStream();
        reports.exportDetails("project", List.of("next"), exported);
        var lines = exported.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(2, lines.size());
        var paired = json.readTree(lines.getLast());
        assertEquals("paired", paired.path("sampleId").asText());
        assertEquals(0.3, paired.path("scores").path("score").asDouble(), 1e-9);
        assertEquals("无法回答", paired.path("prediction").path("output").path("text").asText());
        assertEquals("direct-evidence", paired.path("prediction").path("output").path("citations").get(0).asText());
        var engineering = reports.engineering("project", List.of("next")).getFirst();
        assertEquals(2, engineering.path("predictions").asInt());
        assertEquals(20, engineering.path("input_tokens").asInt());
        assertEquals(7, engineering.path("ttft").asDouble(), 1e-9);
        assertEquals(3, engineering.path("tpot").asDouble(), 1e-9);
        assertEquals(0.04, engineering.path("total_cost").asDouble(), 1e-9);
        String materialized = Files.readString(repository.resolve(
                "hub-eval-engine/src/main/resources/analytics/migration/V2__eval_report_observation.sql"));
        run(materialized, Map.of());
        run(materialized, Map.of());
        run("ALTER TABLE eval_sample_results MATERIALIZE COLUMN report_observation SETTINGS mutations_sync=2", Map.of());
        when(client.hasStoredReportObservation()).thenReturn(true);
        var withStoredObservation = reports.engineering("project", List.of("next")).getFirst();
        assertEquals(engineering.path("total_cost"), withStoredObservation.path("total_cost"));
        assertEquals(engineering.path("input_tokens"), withStoredObservation.path("input_tokens"));
        assertEquals(engineering.path("tpot"), withStoredObservation.path("tpot"));

        var params = new HashMap<>(ReportQueries.scope("project", List.of("base", "next")));
        params.putAll(Map.of("baseline", "base", "candidate", "next", "metric", "score", "size", "1", "offset", "0"));
        var counts = reports.diffCounts(params);
        assertEquals(1, counts.path("regressed").asInt());
        assertEquals(1, counts.path("baseline_only").asInt());
        assertEquals(1, counts.path("candidate_only").asInt());
        assertEquals(-0.5, reports.diffPage(params).getFirst().path("delta").asDouble(), 1e-9);
        params.put("offset", "1");
        assertEquals(List.of(), reports.diffPage(params));

        String selected = Base64.getEncoder().encodeToString("[\"paired\"]".getBytes(StandardCharsets.UTF_8));
        params.putAll(Map.of("threshold", "0.6", "category", "REFUSAL", "offset", "0", "samples", selected));
        assertEquals("REFUSAL", reports.clusters(params).getFirst().path("category").asText());
        assertEquals("paired", reports.badcases(params, false).getFirst().path("sample_id").asText());
        assertEquals(1, reports.badcases(params, true).size());
        run(Files.readString(repository.resolve(
                "hub-eval-engine/src/main/resources/analytics/migration/V3__eval_report_answer.sql")), Map.of());
        when(client.hasStoredReportAnswer()).thenReturn(true);
        assertEquals("REFUSAL", reports.clusters(params).getFirst().path("category").asText());

        params.putAll(Map.of("metrics", "score", "order", "score", "currency", "USD", "expected", "2"));
        var ranks = reports.leaderboard(params);
        assertEquals("target-a", ranks.getFirst().path("target_id").asText());
        assertEquals(2, ranks.getFirst().path("sample_count").asLong());
        assertEquals(2, ranks.getFirst().path("scored_samples").asLong());
        assertEquals(2, ranks.getFirst().path("cached_observations").asLong());
        assertEquals(16, ranks.getFirst().path("sample_fingerprint").asText().length());
        assertEquals(2, reports.leaderboardCount(params));
        params.put("expected", "3");
        assertEquals(0, reports.leaderboardCount(params));
    }

    /**
     * 验证红线使用原始评分与逐样本结论，并检测样本缺失和覆盖修订。
     *
     * @throws Exception ClickHouse 建表或查询失败。
     */
    @Test
    void preservesLatestRawScoresAndBlockerEvidence() throws Exception {
        Path repo = Path.of(System.getProperty("hub.repo-root", ".."));
        run(Files.readString(repo.resolve(
                "hub-eval-engine/src/main/resources/analytics/migration/V1__eval_sample_results.sql")), Map.of());
        run("""
                INSERT INTO eval_sample_results
                    (project_id, eval_task_id, target_id, config_hash, sample_id, sample_hash, split,
                     scores, raw_scores, passed, event_month, revision)
                SELECT 'gate-project', 'gate-task', 'target', repeat('a', 64), sample, repeat('b', 64),
                    'EVAL', map('quality', 0.9), map('quality', raw), map('quality', ok), '2026-12-01', revision
                FROM values('sample String, raw Float64, ok UInt8, revision UInt64',
                    ('unsafe', 90, 1, 1), ('good', 98, 1, 1), ('unsafe', 92, 0, 2))
                """, Map.of());
        var client = mock(ClickHouseClient.class);
        when(client.execute(anyString(), anyMap())).thenAnswer(call -> run(call.getArgument(0), call.getArgument(1)));
        var json = new ObjectMapper();
        var analytics = new GateAnalytics(client, new ReportQueries(client, json), json, new ReportPricing.Properties());
        var rules = List.of(
                new GateRuleConfig("quality", ComparisonOperator.GTE, 90.0, null, null, true, null),
                new GateRuleConfig("quality", ComparisonOperator.GTE, 95.0, null, null, true, null));
        var results = analytics.find("gate-project", "gate-task", "target", 2, rules);
        assertEquals(95, results.get(0).getValue().doubleValue(), 1e-9);
        assertEquals(1, results.get(0).getViolations());
        assertEquals(List.of("unsafe"), results.get(0).getSampleIds());
        var unavailable = analytics.find("gate-project", "gate-task", "target", 3, rules).get(1);
        assertEquals(null, unavailable.getValue());
        assertEquals(2, unavailable.getViolations());
        assertEquals(Map.of(), analytics.find("other-project", "gate-task", "target", 2, rules));
        run("""
                INSERT INTO eval_sample_results
                    (project_id, eval_task_id, target_id, config_hash, sample_id, sample_hash, split,
                     raw_scores, passed, event_month, revision, prediction_json)
                SELECT 'gate-project', 'reference', 'target', repeat('a', 64), sample, repeat('b', 64),
                    'EVAL', map('quality', raw), map('quality', 1), '2026-12-01', 1, tags
                FROM values('sample String, raw Float64, tags String',
                    ('unsafe', 92, '{"sampleTags":["risk"]}'), ('good', 98, '{}'))
                """, Map.of());
        assertEquals(1.0, analytics.probability("gate-project", "gate-task", "reference", rules.getFirst()));
        rules.getFirst().setSliceTag("risk");
        var slice = analytics.find("gate-project", "reference", "target", 2, rules);
        assertEquals(92, slice.get(0).getValue().doubleValue(), 1e-9);
    }

    /**
     * 创建固定样本，旧修订和新修订跨独立数据片写入时仍应正确聚合。
     *
     * @param project 项目。
     * @param task 子任务。
     * @param target 被测版本。
     * @param sample 样本。
     * @param score 归一化评分。
     * @param latency 延迟。
     * @param revision 修订号。
     * @return 测试 SQL 行。
     */
    private String row(String project, String task, String target, String sample, double score, int latency, int revision) {
        String prediction = """
                {"sampleTags":["math","math"],"output":{"text":"%s","citations":["direct-evidence"]},"tpotMs":3,"reporting":{"billedInputTokens":10,
                "billedOutputTokens":5,"cacheHit":0,"cost":0.02,"currency":"USD"}}
                """.formatted(score < 0.6 ? "无法回答" : "有效回答").strip();
        return "('%s','%s','%s','%s','%s','%s','EVAL','%s',{'score':%s},%d,7,'2026-12-01','2026-12-08 00:00:00',%d)"
                .formatted(project, task, target, "0".repeat(64), sample, "1".repeat(64), prediction, score,
                        latency, revision);
    }

    /**
     * 运行真实 ClickHouse Local 进程并保留独立错误日志。
     *
     * @param sql 待执行查询。
     * @param params 查询参数。
     * @return JSONEachRow 结果。
     * @throws Exception 进程超时或 SQL 执行失败。
     */
    private String run(String sql, Map<String, String> params) throws Exception {
        String executable = System.getenv("HUB_IT_CLICKHOUSE_LOCAL");
        var command = new ArrayList<String>();
        boolean wsl = ClickHouseDirectory.usesWsl();
        if (wsl) {
            command.addAll(List.of("wsl.exe", "--", "env", "LC_ALL=C.UTF-8"));
        }
        Path query = Files.createTempFile(directory, "query-", ".sql");
        Files.writeString(query, sql);
        command.addAll(List.of(executable, "local", "--max_threads=2", "--path",
                ClickHouseDirectory.cliPath(directory.resolve("data")),
                "--queries-file", ClickHouseDirectory.cliPath(query)));
        params.forEach((key, value) -> command.add("--param_" + key + "=" + value));
        Path stdout = Files.createTempFile(directory, "stdout-", ".txt");
        Path stderr = Files.createTempFile(directory, "stderr-", ".txt");
        var process = new ProcessBuilder(command).redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("ClickHouse Local 查询超时");
        }
        if (process.exitValue() != 0) {
            // WSL 启动警告可能混用其他编码，保留 ClickHouse 的原始错误信息。
            throw new AssertionError(new String(Files.readAllBytes(stderr), StandardCharsets.UTF_8) + "\n" + sql);
        }
        return Files.readString(stdout, StandardCharsets.UTF_8);
    }
}
