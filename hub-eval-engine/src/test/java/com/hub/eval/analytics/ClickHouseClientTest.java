package com.hub.eval.analytics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.sun.net.httpserver.HttpServer;
import jakarta.validation.Validation;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 通过真实本地 HTTP 验证 ClickHouse 请求编码、凭证边界及失败处理，不替代真实建表验收。 */
class ClickHouseClientTest {

    /** 测试上游返回的 HTTP 状态。 */
    private static final AtomicInteger STATUS = new AtomicInteger(200);

    /** 测试上游接收的请求次数。 */
    private static final AtomicInteger CALLS = new AtomicInteger();

    /** 最近请求的 UTF-8 正文。 */
    private static final AtomicReference<String> BODY = new AtomicReference<>();

    /** 最近请求的查询参数。 */
    private static final AtomicReference<String> QUERY = new AtomicReference<>();

    /** 最近请求的测试认证头，仅包含固定假凭证。 */
    private static final AtomicReference<String> AUTHORIZATION = new AtomicReference<>();

    /** 当前测试独占的随机端口 HTTP 上游。 */
    private static final HttpServer SERVER = startServer();

    /** 为每个场景重置测试上游状态，避免测试顺序影响结果。 */
    @BeforeEach
    void resetServer() {
        STATUS.set(200);
        CALLS.set(0);
        BODY.set(null);
        QUERY.set(null);
        AUTHORIZATION.set(null);
    }

    /** 验证 SQL 使用 POST 正文及 UTF-8，数据库参数和认证头正确传递。 */
    @Test
    void sendsSqlToConfiguredDatabaseWithoutPuttingCredentialsInUrl() {
        try (var client = new ClickHouseClient(properties())) {
            assertEquals("1\n", client.execute("SELECT '中文'"));
            assertEquals("SELECT '中文'", BODY.get());
            assertEquals("database=hub_eval&wait_end_of_query=1", QUERY.get());
            assertEquals(
                    "Basic "
                            + Base64.getEncoder()
                                    .encodeToString(
                                            "tester:fake-secret".getBytes(StandardCharsets.UTF_8)),
                    AUTHORIZATION.get());
        }
    }

    /** 验证样本标识等业务值使用独立的 URL 参数编码，SQL 占位符保持原样。 */
    @Test
    void bindsReportValuesWithoutChangingSql() {
        try (var client = new ClickHouseClient(properties())) {
            String query = "SELECT {samples:String}";
            client.execute(query, Map.of("samples", "4Lit+L+a/=="));
            assertEquals(query, BODY.get());
            assertEquals("database=hub_eval&wait_end_of_query=1&param_samples=4Lit%2BL%2Ba%2F%3D%3D", QUERY.get());
        }
    }

    /** 验证服务端错误不回显 SQL 或数据内容，并且没有自动重试。 */
    @Test
    void rejectsFailedResponseWithoutLeakingBodyOrRetrying() {
        STATUS.set(500);

        try (var client = new ClickHouseClient(properties())) {
            var error = assertThrows(IllegalStateException.class, () -> client.execute("SELECT 1"));
            assertEquals("ClickHouse returned HTTP 500", error.getMessage());
            assertFalse(error.getMessage().contains("private-data"));
            assertEquals(1, CALLS.get());
        }
    }

    /** 验证重定向被拒绝，避免数据库凭证跟随到另一个目标。 */
    @Test
    void refusesRedirects() {
        STATUS.set(302);

        try (var client = new ClickHouseClient(properties())) {
            assertThrows(IllegalStateException.class, () -> client.execute("SELECT 1"));
            assertEquals(1, CALLS.get());
        }
    }

    /** 验证空值和空白 SQL 在发送请求前被拒绝。 */
    @Test
    void rejectsMissingSqlBeforeConnecting() {
        try (var client = new ClickHouseClient(properties())) {
            assertThrows(IllegalArgumentException.class, () -> client.execute(null));
            assertThrows(IllegalArgumentException.class, () -> client.execute(" "));
            assertEquals(0, CALLS.get());
        }
    }

    /** 验证缺少认证或非法地址在联网前被拒绝，错误消息不包含配置值。 */
    @Test
    void rejectsMissingCredentialsAndUnsafeConfigurationBeforeConnecting() {
        assertThrows(IllegalArgumentException.class, () -> new ClickHouseClient(null));
        for (String password : new String[] {null, "", "  "}) {
            var configuration = properties();
            configuration.setPassword(password);
            assertThrows(IllegalArgumentException.class, () -> new ClickHouseClient(configuration));

            try (var factory = Validation.buildDefaultValidatorFactory()) {
                assertFalse(factory.getValidator().validate(configuration).isEmpty());
            }
        }
        var configuration = properties();
        configuration.setEndpoint(URI.create("http://tester:fake-secret@localhost:8123"));
        var error =
                assertThrows(
                        IllegalArgumentException.class, () -> new ClickHouseClient(configuration));
        assertFalse(error.getMessage().contains("fake-secret"));
        configuration.setEndpoint(null);
        assertThrows(IllegalArgumentException.class, () -> new ClickHouseClient(configuration));
        configuration.setEndpoint(properties().getEndpoint());
        configuration.setUsername(" ");
        assertThrows(IllegalArgumentException.class, () -> new ClickHouseClient(configuration));
        configuration.setUsername("tester");
        configuration.setDatabase("unsafe;database");
        assertThrows(IllegalArgumentException.class, () -> new ClickHouseClient(configuration));
        assertEquals(0, CALLS.get());
    }

    /** 验证地址不能包含凭证、片段或查询，数据库名只能使用安全标识符。 */
    @Test
    void validatesConnectionBoundaries() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var properties = properties();
            assertTrue(validator.validate(properties).isEmpty());
            for (String value :
                    new String[] {
                        "file:///tmp/data",
                        "http://user:secret@localhost:8123",
                        "http://localhost:8123?query=SELECT",
                        "http://localhost:8123#fragment"
                    }) {
                properties.setEndpoint(URI.create(value));
                assertFalse(validator.validate(properties).isEmpty());
            }
            properties = properties();
            properties.setDatabase("unsafe;database");
            assertFalse(validator.validate(properties).isEmpty());
            assertFalse(properties().toString().contains("fake-secret"));
        }
    }

    /**
     * 创建只指向本地测试上游的连接参数。
     *
     * @return 使用固定假凭证的合法配置。
     */
    private static ClickHouseProperties properties() {
        var properties = new ClickHouseProperties();
        properties.setEndpoint(URI.create("http://127.0.0.1:" + SERVER.getAddress().getPort()));
        properties.setDatabase("hub_eval");
        properties.setUsername("tester");
        properties.setPassword("fake-secret");

        return properties;
    }

    /**
     * 启动可以记录请求且能返回拒绝响应的 HTTP 测试上游。
     *
     * @return 监听随机端口的本地 HTTP 服务。
     */
    private static HttpServer startServer() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(
                    "/",
                    exchange -> {
                        CALLS.incrementAndGet();
                        BODY.set(
                                new String(
                                        exchange.getRequestBody().readAllBytes(),
                                        StandardCharsets.UTF_8));
                        QUERY.set(exchange.getRequestURI().getRawQuery());
                        AUTHORIZATION.set(exchange.getRequestHeaders().getFirst("Authorization"));

                        if (STATUS.get() == 302) {
                            exchange.getResponseHeaders()
                                    .set(
                                            "Location",
                                            "http://127.0.0.1:"
                                                    + server.getAddress().getPort()
                                                    + "/redirected");
                        }

                        byte[] body =
                                (STATUS.get() == 200 ? "1\n" : "private-data: SQL server error")
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(STATUS.get(), body.length);

                        try (var output = exchange.getResponseBody()) {
                            output.write(body);
                        }
                    });
            server.start();

            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("无法启动 ClickHouse HTTP 测试上游", exception);
        }
    }

    /** 释放本地 HTTP 测试服务，不影响已有中间件。 */
    @AfterAll
    static void stopServer() {
        SERVER.stop(0);
    }
}
