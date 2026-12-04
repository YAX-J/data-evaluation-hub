package com.hub.eval.analytics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** 显式 middleware-it 验证真实专用账号、初始表及认证拒绝，不写评测样本。 */
class ClickHouseMiddlewareIT {

    /**
     * 验证相同 V1 可重复执行且现有表引擎与最小授权符合设计。
     *
     * @throws Exception 真实连接或资源读取失败时令验收失败。
     */
    @Test
    void initializesExistingSchemaIdempotentlyWithDedicatedAccount() throws Exception {
        var configuration = properties();
        assertEquals("hub_eval", configuration.getUsername());
        assertEquals("hub_eval", configuration.getDatabase());

        try (var client = new ClickHouseClient(configuration)) {
            client.initializeSchema();
            client.initializeSchema();
            assertEquals("hub_eval", client.execute("SELECT currentUser()").strip());
            assertEquals(
                    "ReplacingMergeTree",
                    client.execute(
                                    """
                                        SELECT engine FROM system.tables
                                        WHERE database = currentDatabase() AND name = 'eval_sample_results'
                                        \
                                        """)
                            .strip());
            var grants = client.execute("SHOW GRANTS");
            assertTrue(grants.contains("SELECT, INSERT, CREATE TABLE ON hub_eval.*"));
            assertTrue(grants.contains("TABLE ENGINE ON ReplacingMergeTree"));
            assertEquals(2, grants.lines().filter(line -> !line.isBlank()).count());
        }
    }

    /**
     * 验证匿名与错误密码不能读取明细；仅处理状态码，不记录远程 SQL 错误正文。
     *
     * @throws Exception 网络失败时令验收失败。
     */
    @Test
    void deniesAnonymousAndWrongPasswordRequests() throws Exception {
        var configuration = properties();

        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            for (boolean authenticated : List.of(false, true)) {
                var request =
                        HttpRequest.newBuilder(configuration.getEndpoint())
                                .timeout(Duration.ofSeconds(10));

                if (authenticated) {
                    var value = configuration.getUsername() + ":invalid-" + UUID.randomUUID();
                    request.header(
                            "Authorization",
                            "Basic "
                                    + Base64.getEncoder()
                                            .encodeToString(
                                                    value.getBytes(StandardCharsets.UTF_8)));
                }

                var response =
                        client.send(
                                request.POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        "SELECT count() FROM"
                                                            + " hub_eval.eval_sample_results"))
                                        .build(),
                                HttpResponse.BodyHandlers.discarding());
                assertTrue(
                        response.statusCode() == 401 || response.statusCode() == 403,
                        "ClickHouse 必须拒绝无效认证");
            }
        }
    }

    /**
     * 读取应用使用的私有连接配置；显式验收缺少参数时直接失败。
     *
     * @return 不包含管理账号的业务连接参数。
     */
    private static ClickHouseProperties properties() {
        var configuration = new ClickHouseProperties();
        configuration.setEndpoint(URI.create(required("HUB_CLICKHOUSE_ENDPOINT")));
        configuration.setDatabase(required("HUB_CLICKHOUSE_DATABASE"));
        configuration.setUsername(required("HUB_CLICKHOUSE_USERNAME"));
        configuration.setPassword(required("HUB_CLICKHOUSE_PASSWORD"));

        return configuration;
    }

    /**
     * 校验环境变量存在，不在异常中回显其内容。
     *
     * @param name 私有连接参数名称。
     * @return 非空参数。
     */
    private static String required(String name) {
        var value = System.getenv(name);
        assertTrue(value != null && !value.isBlank(), () -> "缺少中间件验收参数：" + name);

        return value;
    }
}
