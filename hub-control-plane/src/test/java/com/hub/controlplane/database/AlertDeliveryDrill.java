package com.hub.controlplane.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** 使用真实探针读取控制面，投递目的地固定为本测试创建的本机 HTTP 接收端。 */
final class AlertDeliveryDrill implements AutoCloseable {

    /** 解析探针输出和通知正文，不保留请求头。 */
    private final ObjectMapper json = new ObjectMapper();

    /** 只监听回环地址的测试接收端。 */
    private final HttpServer receiver;

    /** 已收到且幂等键匹配的通知。 */
    private final List<JsonNode> events = new CopyOnWriteArrayList<>();

    /** 本轮独立的通知状态目录。 */
    private final Path state;

    /** 随机端口控制面及测试项目固定参数。 */
    private final List<String> command;

    /**
     * 初始化不依赖已有通知端点的接收器。
     *
     * @param port 测试控制面随机端口。
     * @param project 专用项目。
     * @throws IOException 无法创建本机接收器或临时目录。
     */
    AlertDeliveryDrill(int port, String project) throws IOException {
        var root = Path.of(System.getProperty("hub.repo-root", "..")).toRealPath();
        state = Files.createTempDirectory(root.resolve("target"), "alert-drill-");
        command = List.of("pwsh", "-NoProfile", "-File", root.resolve("scripts/Invoke-ProjectAlert.ps1").toString(),
                "-Gateway", "http://127.0.0.1:" + port, "-ProjectId", project, "-StateDirectory", state.toString());
        receiver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        receiver.createContext("/receive", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                var event = json.readTree(exchange.getRequestBody().readNBytes(4096));
                if (!"POST".equals(exchange.getRequestMethod()) || headers.containsKey("Cookie")
                        || headers.containsKey("Authorization") || !project.equals(event.path("projectId").asText())
                        || !event.required("eventId").asText().equals(headers.getFirst("Idempotency-Key"))) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                events.add(event);
                exchange.sendResponseHeaders(204, -1);
            }
        });
        receiver.start();
    }

    /**
     * 分别核对失联、重复采样和恢复，使用真实会话且绝不继承外部接收地址或令牌。
     *
     * @param session 仅通过子进程环境传递的临时会话。
     * @param down 是否处于失联窗口。
     * @param duplicate 是否为不应产生新通知的重复采样。
     * @throws Exception 脚本失败、超时或未收到预期事件。
     */
    void sample(String session, boolean down, boolean duplicate) throws Exception {
        var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        var env = builder.environment();
        env.keySet().removeIf(key -> key.startsWith("HUB_") || key.startsWith("PG"));
        env.put("HUB_OPERATIONS_SESSION", session);
        env.put("HUB_OPERATIONS_WEBHOOK", "http://127.0.0.1:" + receiver.getAddress().getPort() + "/receive");
        var process = builder.start();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
            throw new AssertionError("回环通知超时");
        }
        assertEquals(down ? 3 : 0, process.exitValue());
        var summary = json.readTree(process.getInputStream());
        assertEquals(duplicate ? 0 : 1, summary.required("Receipts").size());
        assertEquals(down ? 1 : 2, events.size());
        if (!duplicate) {
            var event = events.getLast();
            var receipt = summary.required("Receipts").get(0);
            assertEquals(204, receipt.required("HttpStatus").asInt());
            assertEquals(event.required("eventId"), receipt.required("EventId"));
            assertEquals(List.of("COLLECTION_UNAVAILABLE"),
                    json.convertValue(event.required(down ? "opened" : "resolved"), List.class));
            if (!down) {
                assertTrue(event.required("active").isEmpty());
                assertNotEquals(events.getFirst().get("eventId"), event.get("eventId"));
                System.out.println("CONTROL_ALERT_ROUNDTRIP_OK");
            }
        }
    }

    /**
     * 停止接收器并只删除本次新建目录内的状态文件。
     *
     * @throws IOException 本次演练状态无法回收。
     */
    @Override
    public void close() throws IOException {
        receiver.stop(0);
        try (var files = Files.list(state)) {
            for (var file : files.toList()) {
                Files.delete(file);
            }
        }
        Files.delete(state);
    }
}
