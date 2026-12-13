package com.hub.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

/** 通过真实 HTTP 上游验证服务边界、请求保留和入口身份头清理。 */
@SpringBootTest(
        classes = HubGatewayApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class GatewayRoutingIntegrationTest {

    /** 分别标识三个业务服务的本地测试上游。 */
    private static final Map<String, HttpServer> UPSTREAMS =
            Map.of(
                    "control",
                    startUpstream("control"),
                    "pipeline",
                    startUpstream("pipeline"),
                    "eval",
                    startUpstream("eval"));

    /** 当前测试网关的 HTTP 客户端。 */
    private final WebTestClient client;

    /**
     * 接收绑定随机端口的网关客户端。
     *
     * @param client Spring 测试容器提供的客户端。
     */
    @Autowired
    GatewayRoutingIntegrationTest(WebTestClient client) {
        this.client = client;
    }

    /**
     * 确认 Spring Boot 重载日志配置后，网关实际使用的 Nacos 日志仍会脱敏。
     *
     * @param output 仅使用虚构令牌的控制台输出。
     */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void protectsNacosRetriesAfterStartup(CapturedOutput output) {
        LoggerFactory.getLogger("com.alibaba.nacos.common.remote.client").warn(
                "Send request fail, request = SubscribeServiceRequest{headers={accessToken={}, app=hub}}, retryTimes = 2",
                "synthetic-retry-token");
        assertTrue(output.getOut().contains("accessToken=[REDACTED], app=hub"));
        assertFalse(output.getAll().contains("synthetic-retry-token"));
        assertFalse(output.getAll().contains("%nopex"));
    }

    /**
     * 把本地直连路由替换为测试上游的随机端口。
     *
     * @param registry 当前测试环境的动态配置注册器。
     */
    @DynamicPropertySource
    static void configureRoutes(DynamicPropertyRegistry registry) {
        registry.add("hub.gateway.control-plane-uri", () -> address("control"));
        registry.add("hub.gateway.pipeline-uri", () -> address("pipeline"));
        registry.add("hub.gateway.eval-engine-uri", () -> address("eval"));
    }

    /**
     * 验证已约定的项目级 API 分配给正确服务，保留完整项目路径。
     *
     * @param path 前端既有的 API 路径。
     * @param service 预期处理该路径的服务。
     */
    @ParameterizedTest
    @CsvSource({
        "/api/v1/auth/me,control",
        "/api/v1/health,control",
        "/api/v1/projects/p/datasets,control",
        "/api/v1/projects/p/plugins,control",
        "/api/v1/projects/p/pipelines,pipeline",
        "/api/v1/projects/p/pipelines/f/runs,pipeline",
        "/api/v1/projects/p/suts,eval",
        "/api/v1/projects/p/suts/s/test,eval",
        "/api/v1/projects/p/suites,eval",
        "/api/v1/projects/p/evaluations,eval",
        "/api/v1/projects/p/evaluations/t/report,eval",
        "/api/v1/projects/p/gates/g/evaluate,eval",
        "/api/v1/projects/p/gate-results,eval",
        "/api/v1/projects/p/leaderboard,eval",
        "/api/v1/projects/p/arena/next,eval"
    })
    void routesExistingApiPathsToTheirOwningService(String path, String service) {
        client.get()
                .uri(path + "?page=2")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.service")
                .isEqualTo(service)
                .jsonPath("$.path")
                .isEqualTo(path + "?page=2");
    }

    /** 验证写请求、会话和幂等头可以透传，外部身份头被删除且请求标识由网关生成。 */
    @Test
    void preservesWriteRequestAndSessionButRejectsSpoofedIdentityHeaders() {
        var result =
                client.post()
                        .uri("/api/v1/projects/p/pipelines")
                        .header("Cookie", "HUB_SESSION=example")
                        .header("X-XSRF-TOKEN", "csrf")
                        .header("Idempotency-Key", "once")
                        .header("X-User-Id", "admin")
                        .header("X-Project-Id", "other")
                        .header("X-Roles", "ADMIN")
                        .header("X-Internal-Token", "forged")
                        .header("X-Hub-Service", "forged")
                        .header("X-Hub-Service-Token", "forged")
                        .header("X-Request-Id", "forged")
                        .bodyValue("request-body")
                        .exchange()
                        .expectStatus()
                        .isOk()
                        .expectHeader()
                        .exists("X-Request-Id")
                        .expectBody()
                        .jsonPath("$.method")
                        .isEqualTo("POST")
                        .jsonPath("$.body")
                        .isEqualTo("request-body")
                        .jsonPath("$.cookie")
                        .isEqualTo("HUB_SESSION=example")
                        .jsonPath("$.csrf")
                        .isEqualTo("csrf")
                        .jsonPath("$.idempotency")
                        .isEqualTo("once")
                        .jsonPath("$.spoofed")
                        .isEqualTo(false)
                        .jsonPath("$.requestId")
                        .value(value -> assertNotEquals("forged", value))
                        .returnResult();

        try {
            assertEquals(
                    result.getResponseHeaders().getFirst("X-Request-Id"),
                    new ObjectMapper()
                            .readTree(result.getResponseBody())
                            .get("requestId")
                            .asText());
        } catch (IOException exception) {
            fail("网关返回的测试 JSON 无法恢复", exception);
        }
    }

    /** 验证业务拒绝响应保持原状态码与原响应体，不被网关包装为成功。 */
    @Test
    void preservesUpstreamRejection() {
        client.get()
                .uri("/api/v1/projects/p/forbidden")
                .exchange()
                .expectStatus()
                .isForbidden()
                .expectBody()
                .jsonPath("$.code")
                .isEqualTo("FORBIDDEN");
    }

    /** 验证内部接口及未开放管理端点没有公开路由。 */
    @Test
    void doesNotRouteInternalOrSensitiveManagementPaths() {
        for (String path :
                new String[] {"/internal/datasets", "/actuator/env", "/actuator/gateway/routes"}) {
            client.get().uri(path).exchange().expectStatus().isNotFound();
        }
        client.get()
                .uri("/actuator/health")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.status")
                .isEqualTo("UP");
    }

    /**
     * 读取指定上游的本地监听地址。
     *
     * @param service 测试上游标识。
     * @return 包含随机端口的 HTTP 地址。
     */
    private static String address(String service) {
        return "http://127.0.0.1:" + UPSTREAMS.get(service).getAddress().getPort();
    }

    /**
     * 启动只用于检查转发内容的上游，不提供模拟业务能力。
     *
     * @param service 写入测试响应的服务标识。
     * @return 已启动的本地 HTTP 上游。
     */
    private static HttpServer startUpstream(String service) {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(
                    "/",
                    exchange -> {
                        var headers = exchange.getRequestHeaders();
                        boolean forbidden =
                                exchange.getRequestURI().getPath().endsWith("/forbidden");
                        var response = new LinkedHashMap<String, Object>();
                        response.put("service", service);
                        response.put("path", exchange.getRequestURI().toString());
                        response.put("method", exchange.getRequestMethod());
                        response.put(
                                "body",
                                new String(
                                        exchange.getRequestBody().readAllBytes(),
                                        StandardCharsets.UTF_8));
                        response.put("cookie", headers.getFirst("Cookie"));
                        response.put("csrf", headers.getFirst("X-XSRF-TOKEN"));
                        response.put("idempotency", headers.getFirst("Idempotency-Key"));
                        response.put("requestId", headers.getFirst("X-Request-Id"));
                        response.put(
                                "spoofed",
                                headers.containsKey("X-User-Id")
                                        || headers.containsKey("X-Project-Id")
                                        || headers.containsKey("X-Roles")
                                        || headers.containsKey("X-Internal-Token")
                                        || headers.containsKey("X-Hub-Service")
                                        || headers.containsKey("X-Hub-Service-Token"));
                        response.put("code", forbidden ? "FORBIDDEN" : "OK");
                        byte[] body = new ObjectMapper().writeValueAsBytes(response);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(forbidden ? 403 : 200, body.length);

                        try (var output = exchange.getResponseBody()) {
                            output.write(body);
                        }
                    });
            server.start();

            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("无法启动网关测试上游", exception);
        }
    }

    /** 释放所有本地上游端口，避免影响后续服务测试。 */
    @AfterAll
    static void stopUpstreams() {
        UPSTREAMS.values().forEach(server -> server.stop(0));
    }
}
