package com.hub.eval.analytics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * 使用真实 ClickHouse Local 验证百万行明细聚合的响应时间基线。
 *
 * <p>默认不参与任何构建阶段：必须同时设置 {@code HUB_IT_CLICKHOUSE_LOCAL}（ClickHouse 可执行文件路径）
 * 与 {@code HUB_IT_BENCHMARK=1}。行数可通过 {@code HUB_IT_BENCHMARK_ROWS} 调整，用于评估不同数据量下的
 * 报告查询耗时；断言阈值为单次查询 1 秒。
 */
@EnabledIfEnvironmentVariable(named = "HUB_IT_CLICKHOUSE_LOCAL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "HUB_IT_BENCHMARK", matches = "1")
class ReportQueriesBenchmarkIT {

    /** 默认基准行数：一百万行评测明细。 */
    private static final int DEFAULT_ROWS = 1_000_000;

    /** 单次聚合查询允许的最大耗时（毫秒）。 */
    private static final long MAX_QUERY_MILLIS = 1_000L;

    /** ClickHouse Local 在标准错误输出每条查询的执行秒数。 */
    private static final Pattern QUERY_TIME = Pattern.compile("(?m)^(\\d+\\.\\d+)\\s*$");

    /** 当前一次报告请求累计的 SQL 执行毫秒数。 */
    private long queryMillis;

    /** 表结构、脚本与数据文件的独立临时目录。 */
    @TempDir
    Path directory;

    /**
     * 物化观测列后测量百万行报告聚合 SQL，单独记录启动本地 CLI 的开销。
     *
     * @throws Exception 准备数据或执行查询失败。
     */
    @Test
    void aggregatesMillionRowsWithinOneSecond() throws Exception {
        int rows = benchmarkRows();
        Path repository = Path.of(System.getProperty("hub.repo-root", "..")).toAbsolutePath().normalize();
        String ddl =
                Files.readString(
                        repository.resolve(
                                "hub-eval-engine/src/main/resources/analytics/migration/V1__eval_sample_results.sql"));
        run(ddl, Map.of());
        String materialized =
                Files.readString(
                        repository.resolve(
                                "hub-eval-engine/src/main/resources/analytics/migration/V2__eval_report_observation.sql"));
        run(materialized, Map.of());
        run(bulkInsert(rows), Map.of());
        run(
                "ALTER TABLE eval_sample_results MATERIALIZE COLUMN report_observation SETTINGS mutations_sync=2",
                Map.of());

        var client = mock(ClickHouseClient.class);
        when(client.execute(anyString(), anyMap()))
                .thenAnswer(call -> run(call.getArgument(0), call.getArgument(1)));
        when(client.hasStoredReportObservation()).thenReturn(true);
        var reports = new ReportQueries(client, new ObjectMapper());

        var tasks = List.of("benchmark-task");
        long metricsMillis = measure(() -> assertEquals(rows, reports.metrics("project", tasks).getFirst().path("size").asInt()));
        long engineeringMillis = measure(() ->
                assertEquals(rows, reports.engineering("project", tasks).getFirst().path("predictions").asInt()));

        System.out.printf(
                "ClickHouse 百万行基准：rows=%d metrics=%dms engineering=%dms%n",
                rows, metricsMillis, engineeringMillis);
        assertTrue(metricsMillis < MAX_QUERY_MILLIS, "评分聚合超过 1 秒：" + metricsMillis + "ms");
        assertTrue(engineeringMillis < MAX_QUERY_MILLIS, "工程指标聚合超过 1 秒：" + engineeringMillis + "ms");
    }

    /**
     * 读取基准行数，未设置时使用一百万行。
     *
     * @return 正的行数。
     */
    private int benchmarkRows() {
        String configured = System.getenv("HUB_IT_BENCHMARK_ROWS");

        if (configured == null || configured.isBlank()) {
            return DEFAULT_ROWS;
        }

        return Math.max(1, Integer.parseInt(configured.trim()));
    }

    /**
     * 用 numbers 表批量生成确定性的评测明细，避免随机函数导致结果不可复现。
     *
     * @param rows 生成行数。
     * @return 批量写入 SQL。
     */
    private String bulkInsert(int rows) {
        String prediction =
                """
                {"output":{"text":"有效回答"},"tpotMs":3,"reporting":{"billedInputTokens":10,
                "billedOutputTokens":5,"cacheHit":0,"cost":0.02,"currency":"USD"}}
                """.strip().replace("'", "''");

        return """
                INSERT INTO eval_sample_results
                (project_id, eval_task_id, target_id, config_hash, sample_id, sample_hash, split,
                 prediction_json, scores, latency_ms, ttft_ms, event_month, observed_at, revision)
                SELECT
                    'project',
                    'benchmark-task',
                    'target',
                    repeat('0', 64),
                    'sample-' || toString(number),
                    repeat('1', 64),
                    'EVAL',
                    '%s',
                    map('score', toFloat64(number %% 100) / 100),
                    toUInt32(10 + number %% 990),
                    toUInt32(5 + number %% 50),
                    toDate('2026-12-01'),
                    toDateTime('2026-12-08 00:00:00'),
                    toUInt32(1)
                FROM numbers(%d)
                """
                .formatted(prediction, rows);
    }

    /**
     * 执行一次报告请求，返回 ClickHouse 实际执行 SQL 的累计毫秒数。
     *
     * @param action 查询动作。
     * @return SQL 执行耗时毫秒。
     * @throws Exception 查询失败。
     */
    private long measure(ThrowingAction action) throws Exception {
        queryMillis = 0;
        long started = System.nanoTime();
        action.run();
        System.out.printf("ClickHouse SQL=%dms，含 CLI 进程=%dms%n", queryMillis,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        return queryMillis;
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
        boolean wsl = File.separatorChar == '\\' && executable.startsWith("/");

        if (wsl) {
            command.addAll(List.of("wsl.exe", "--", "env", "LC_ALL=C.UTF-8"));
        }

        Path query = Files.createTempFile(directory, "query-", ".sql");
        Files.writeString(query, sql);
        int threads = Math.min(4, Runtime.getRuntime().availableProcessors());
        command.addAll(
                List.of(
                        executable,
                        "local",
                        "--time",
                        "--max_threads=" + threads,
                        "--path",
                        cliPath(directory.resolve("data"), wsl),
                        "--queries-file",
                        cliPath(query, wsl)));
        params.forEach((key, value) -> command.add("--param_" + key + "=" + value));
        Path stdout = Files.createTempFile(directory, "stdout-", ".txt");
        Path stderr = Files.createTempFile(directory, "stderr-", ".txt");
        var process =
                new ProcessBuilder(command).redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();

        if (!process.waitFor(180, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("ClickHouse Local 查询超时");
        }
        // WSL 启动提示可能使用 Windows 编码，ClickHouse 查询计时与报错仍可按行提取。
        String diagnostics = new String(Files.readAllBytes(stderr), StandardCharsets.UTF_8).replace("\0", "");
        if (process.exitValue() != 0) {
            throw new AssertionError(diagnostics + "\n" + sql);
        }
        var timing = QUERY_TIME.matcher(diagnostics);
        if (!timing.find()) {
            throw new AssertionError("ClickHouse Local 未返回查询执行时间：" + diagnostics);
        }
        queryMillis += Math.round(Double.parseDouble(timing.group(1)) * 1000);

        return Files.readString(stdout, StandardCharsets.UTF_8);
    }

    /**
     * 将 Windows 驱动器路径映射至 WSL 的默认挂载目录。
     *
     * @param path Windows 或本机路径。
     * @param wsl 是否使用 WSL。
     * @return 进程可访问路径。
     */
    private String cliPath(Path path, boolean wsl) {
        String value = path.toAbsolutePath().toString();

        return wsl ? "/mnt/" + Character.toLowerCase(value.charAt(0)) + value.substring(2).replace('\\', '/') : value;
    }

    /** 可抛出受检异常的查询动作，便于统一计时。 */
    @FunctionalInterface
    private interface ThrowingAction {

        /**
         * 执行动作。
         *
         * @throws Exception 动作失败。
         */
        void run() throws Exception;
    }
}
