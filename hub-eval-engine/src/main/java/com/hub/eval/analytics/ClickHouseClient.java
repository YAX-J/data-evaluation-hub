package com.hub.eval.analytics;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;

/** 当前服务内部使用的 ClickHouse HTTP 客户端，不对外暴露任意 SQL 执行接口。 */
public final class ClickHouseClient implements AutoCloseable {

    /** 绑定评测数据库的请求地址。 */
    private final URI endpoint;

    /** 当前连接的认证头，不进入日志或异常消息。 */
    private final String authorization;

    /** 复用连接的 HTTP 客户端，禁止跟随重定向传递凭证。 */
    private final HttpClient client;

    /**
     * 初始化连接参数和超时，不在构造入口执行远程写入。
     *
     * @param properties 已通过约束校验的分析库配置。
     * @throws IllegalArgumentException 配置缺失、密码空白或连接参数越界时抛出。
     */
    public ClickHouseClient(ClickHouseProperties properties) {
        if (properties == null
                || properties.getEndpoint() == null
                || !properties.isEndpointValid()
                || properties.getUsername() == null
                || properties.getUsername().isBlank()
                || properties.getPassword() == null
                || properties.getPassword().isBlank()
                || properties.getDatabase() == null
                || !properties.getDatabase().matches("[A-Za-z_][A-Za-z0-9_]*")) {
            // 程序化构造也要失败关闭，不依赖 Spring 绑定校验才能阻止空认证。
            throw new IllegalArgumentException("ClickHouse 连接配置不完整或不合法");
        }

        endpoint =
                URI.create(
                        properties.getEndpoint().toASCIIString()
                                + "?database="
                                + URLEncoder.encode(
                                        properties.getDatabase(), StandardCharsets.UTF_8)
                                + "&wait_end_of_query=1");
        authorization =
                "Basic "
                        + Base64.getEncoder()
                                .encodeToString(
                                        (properties.getUsername() + ":" + properties.getPassword())
                                                .getBytes(StandardCharsets.UTF_8));
        client =
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(3))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
    }

    /** 是否已部署报告物化观测列。 */
    private boolean reportObservationStored;

    /** 已部署可选的难例物化列。 */
    private boolean reportAnswerStored;

    /**
     * 幂等创建初始明细表并识别管理员部署的报告列。
     *
     * @throws IOException 读取随应用发布的建表资源失败时抛出。
     */
    public void initializeSchema() throws IOException {
        var resource = new ClassPathResource("analytics/migration/V1__eval_sample_results.sql");

        try (var input = resource.getInputStream()) {
            execute(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        reportAnswerStored = "1".equals(execute("""
                SELECT count() FROM system.columns
                WHERE database = currentDatabase() AND table = 'eval_sample_results' AND name = 'report_answer'
                """).strip());
        reportObservationStored = "1".equals(execute("""
                SELECT count() FROM system.columns
                WHERE database = currentDatabase() AND table = 'eval_sample_results'
                  AND name = 'report_observation'
                """).strip());
    }

    /**
     * 判断启动时是否识别到报告物化列。
     *
     * @return 已部署 V2 时为真。
     */
    public boolean hasStoredReportObservation() {
        return reportObservationStored;
    }

    /**
     * 执行由服务代码提供的单条 SQL，不自动重试请求。
     *
     * @param sql 受信任的服务内部查询或初始化语句，业务值须另行参数化。
     * @return ClickHouse 的原始文本结果。
     * @throws IllegalArgumentException SQL 为空白时抛出。
     * @throws IllegalStateException 网络失败、请求中断或远程返回非成功状态时抛出。
     */
    public String execute(String sql) {
        return execute(sql, Map.of());
    }

    /**
     * 通过 ClickHouse HTTP 协议绑定查询参数，参数不会拼入 SQL 正文。
     *
     * @param sql 内部固定 SQL。
     * @param parameters ClickHouse 类型化占位符的值。
     * @return 原始查询结果。
     */
    public String execute(String sql, Map<String, String> parameters) {
        return send(sql, parameters, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /**
     * 打开流式查询响应；调用方负责关闭结果流。
     *
     * @param sql 内部固定查询。
     * @param parameters 类型化查询参数。
     * @return 原始结果流。
     */
    public InputStream stream(String sql, Map<String, String> parameters) {
        return send(sql, parameters, HttpResponse.BodyHandlers.ofInputStream());
    }

    /**
     * 使用相同的身份、参数绑定和连接策略提交两类查询。
     *
     * @param sql 内部固定查询。
     * @param parameters 类型化查询参数。
     * @param handler 响应读取方式。
     * @param <T> 结果类型。
     * @return 查询响应。
     */
    private <T> T send(String sql, Map<String, String> parameters, HttpResponse.BodyHandler<T> handler) {
        if (sql == null || sql.isBlank()) {
            throw new IllegalArgumentException("ClickHouse SQL is required");
        }

        var address = new StringBuilder(endpoint.toASCIIString());
        parameters.forEach((key, value) -> {
            if (!key.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throw new IllegalArgumentException("ClickHouse 参数名称无效");
            }
            address.append("&param_").append(key).append('=')
                    .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
        });
        var request =
                HttpRequest.newBuilder(URI.create(address.toString()))
                        .timeout(Duration.ofSeconds(10))
                        .header("Authorization", authorization)
                        .header("Content-Type", "text/plain; charset=utf-8")
                        .POST(HttpRequest.BodyPublishers.ofString(sql, StandardCharsets.UTF_8))
                        .build();

        try {
            var response = client.send(request, handler);

            if (response.statusCode() != 200) {
                if (response.body() instanceof InputStream stream) {
                    stream.close();
                }
                // 服务端错误正文可能含 SQL 和数据片段，不能回显给健康端点或调用方。
                throw new IllegalStateException(
                        "ClickHouse returned HTTP " + response.statusCode());
            }

            return response.body();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("ClickHouse request interrupted", exception);
        } catch (IOException exception) {
            throw new IllegalStateException("ClickHouse connection failed", exception);
        }
    }

    /** 释放 HTTP 客户端连接，在 Spring 容器关闭或测试结束时调用。 */
    @Override
    public void close() {
        client.close();
    }

    /** @return 是否支持物化的难例正文。 */
    public boolean hasStoredReportAnswer() {
        return reportAnswerStored;
    }
}
