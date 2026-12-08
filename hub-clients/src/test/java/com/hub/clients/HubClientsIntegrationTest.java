package com.hub.clients;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.clients.eval.EvaluationClient;
import com.hub.clients.pipeline.PipelineClient;
import com.hub.core.enums.Permission;
import com.sun.net.httpserver.HttpServer;
import feign.FeignException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 使用真实 HTTP 验证客户端直连、服务发现负载均衡和失败传播。 */
@SpringBootTest(
        classes = HubClientsIntegrationTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "hub.clients.enabled=true",
            "hub.internal.service-id=hub-pipeline",
            "spring.cloud.loadbalancer.retry.enabled=false"
        })
@RequiredArgsConstructor(onConstructor_ = @Autowired)
class HubClientsIntegrationTest {

    /** 本地测试上游，不依赖外部注册中心。 */
    private static final HttpServer UPSTREAM = startUpstream();

    /** 用于构造真实非成功响应的状态码。 */
    private static final AtomicInteger STATUS = new AtomicInteger(200);

    /** 记录网络调用次数，验证失败不会自动重试。 */
    private static final AtomicInteger CALLS = new AtomicInteger();

    /** 控制面直连客户端。 */
    private final ControlPlaneClient controlPlane;

    /** 通过 SimpleDiscoveryClient 发现实例的加工客户端。 */
    private final PipelineClient pipeline;

    /** 评测服务直连客户端。 */
    private final EvaluationClient evaluation;

    /**
     * 把两个客户端绑定到直连地址，另一个绑定到服务发现实例。
     *
     * @param registry 当前测试环境的动态配置注册器。
     */
    @DynamicPropertySource
    static void configureClients(DynamicPropertyRegistry registry) {
        String base = "http://127.0.0.1:" + UPSTREAM.getAddress().getPort();
        registry.add("hub.services.control-plane-url", () -> base + "/control");
        registry.add("hub.services.eval-engine-url", () -> base + "/eval");
        registry.add(
                "spring.cloud.discovery.client.simple.instances.hub-pipeline[0].uri", () -> base);
    }

    /** 验证三个客户端都能通过真实网络恢复共享探活视图。 */
    @Test
    void decodesDirectAndDiscoveredServiceResponses() {
        assertEquals("UP", controlPlane.health().getStatus());
        assertEquals("UP", pipeline.health().getStatus());
        assertEquals("UP", evaluation.health().getStatus());
    }

    /** 新增目录及引用客户端真实传输服务令牌和原会话，错误令牌不放行。 */
    @Test
    void catalogsAndReferencesPreserveInternalIdentity() {
        String token = "test-service-token-at-least-32-characters";
        assertEquals("fixture", pipeline.plugins(token).get(0).getPluginId());
        assertEquals("fixture", evaluation.plugins(token).get(0).getPluginId());
        assertEquals(
                403, assertThrows(FeignException.class, () -> pipeline.plugins("bad")).status());
        var credential =
                controlPlane.credentialReference(token, "HUB_SESSION=test-session", "p", "ref");
        assertEquals("********", credential.getMask());
        assertEquals("ref", credential.getId());
        assertEquals(
                403,
                assertThrows(
                                FeignException.class,
                                () ->
                                        controlPlane.credentialReference(
                                                token, "HUB_SESSION=bad", "p", "ref"))
                        .status());
    }

    /** 套件引用客户端保留服务身份、原会话和权限参数，并恢复冻结版本。 */
    @Test
    void evaluationReferencePreservesIdentityAndPartitionContract() {
        String token = "test-service-token-at-least-32-characters";
        var version =
                controlPlane.evaluationReference(
                        token, "HUB_SESSION=test-session", "p", "d", "v", Permission.EVAL_WRITE);
        assertEquals(0L, version.getSplits().get("TRAIN"));
        assertEquals(1L, version.getSplits().get("EVAL"));
        assertEquals("PUBLISHED", version.getStatus());
        assertEquals(
                403,
                assertThrows(
                                FeignException.class,
                                () ->
                                        controlPlane.evaluationReference(
                                                token,
                                                "HUB_SESSION=bad",
                                                "p",
                                                "d",
                                                "v",
                                                Permission.EVAL_WRITE))
                        .status());
    }

    /** 验证非成功响应保留异常语义，并且同一次失败不会自动重复请求。 */
    @Test
    void propagatesUpstreamFailureWithoutRetrying() {
        STATUS.set(503);
        int previous = CALLS.get();

        try {
            assertEquals(
                    503, assertThrows(FeignException.class, () -> controlPlane.health()).status());
            assertEquals(1, CALLS.get() - previous);
        } finally {
            STATUS.set(200);
        }
    }

    /**
     * 启动支持真实状态码的测试探活接口，只接受预期路径。
     *
     * @return 已启动且监听随机端口的本地上游。
     */
    private static HttpServer startUpstream() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(
                    "/",
                    exchange -> {
                        CALLS.incrementAndGet();
                        String path = exchange.getRequestURI().getPath();

                        if (path.endsWith("/evaluation-reference")) {
                            boolean valid =
                                    "test-service-token-at-least-32-characters"
                                                    .equals(
                                                            exchange.getRequestHeaders()
                                                                    .getFirst(
                                                                            "X-Hub-Service-Token"))
                                            && "hub-pipeline"
                                                    .equals(
                                                            exchange.getRequestHeaders()
                                                                    .getFirst("X-Hub-Service"))
                                            && "HUB_SESSION=test-session"
                                                    .equals(
                                                            exchange.getRequestHeaders()
                                                                    .getFirst("Cookie"))
                                            && "permission=EVAL_WRITE"
                                                    .equals(exchange.getRequestURI().getRawQuery());
                            String content =
                                    valid
                                            ? """
                                                {\"id\":\"v\",\"version\":\"v1\",\"contentHash\":null,\"status\":\"PUBLISHED\",
                                                \"sampleCount\":1,\"splits\":{\"TRAIN\":0,\"EVAL\":1,\"GOLD\":0},\"parentVersionIds\":[],
                                                \"createdAt\":\"2026-12-06T00:00:00Z\",\"privacyStatus\":\"PASSED\",\"leakageStatus\":\"PASSED\",
                                                \"importComplete\":true,\"importTaskId\":null}
                                                \
                                                """
                                            : "{}";
                            byte[] response = content.getBytes(StandardCharsets.UTF_8);
                            exchange.getResponseHeaders().set("Content-Type", "application/json");
                            exchange.sendResponseHeaders(valid ? 200 : 403, response.length);

                            try (var output = exchange.getResponseBody()) {
                                output.write(response);
                            }

                            return;
                        }
                        if (path.endsWith("/internal/v1/plugins")
                                || path.equals(
                                        "/control/internal/v1/projects/p/credentials/ref/reference")) {
                            boolean credential = path.contains("/credentials/");
                            boolean authorized =
                                    "test-service-token-at-least-32-characters"
                                                    .equals(
                                                            exchange.getRequestHeaders()
                                                                    .getFirst(
                                                                            "X-Hub-Service-Token"))
                                            && "hub-pipeline"
                                                    .equals(
                                                            exchange.getRequestHeaders()
                                                                    .getFirst("X-Hub-Service"))
                                            && (!credential
                                                    || "HUB_SESSION=test-session"
                                                            .equals(
                                                                    exchange.getRequestHeaders()
                                                                            .getFirst("Cookie")));
                            int result = authorized ? 200 : 403;
                            String content;

                            if (!authorized) {
                                content = "{}";
                            } else if (credential) {
                                content =
                                        "{\"id\":\"ref\",\"name\":\"fixture\",\"description\":\"\","
                                                + "\"kind\":\"SECRET\",\"status\":\"ACTIVE\","
                                                + "\"revision\":1,\"mask\":\"********\"}";
                            } else {
                                content =
                                        "[{\"pluginId\":\"fixture\",\"version\":\"1\","
                                                + "\"name\":\"fixture\",\"description\":\"\","
                                                + "\"kind\":\"OPERATOR\",\"capability\":\"ROW\","
                                                + "\"configSchema\":{\"type\":\"object\"}}]";
                            }

                            byte[] response = content.getBytes(StandardCharsets.UTF_8);
                            exchange.getResponseHeaders().set("Content-Type", "application/json");
                            exchange.sendResponseHeaders(result, response.length);

                            try (var output = exchange.getResponseBody()) {
                                output.write(response);
                            }

                            return;
                        }

                        boolean expected =
                                exchange.getRequestURI()
                                        .getPath()
                                        .matches("(?:/control|/eval)?/actuator/health");
                        int status = expected ? STATUS.get() : 404;
                        byte[] body =
                                (status == 200 ? "{\"status\":\"UP\"}" : "{\"status\":\"DOWN\"}")
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(status, body.length);

                        try (var output = exchange.getResponseBody()) {
                            output.write(body);
                        }
                    });
            server.start();

            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("无法启动客户端测试上游", exception);
        }
    }

    /** 释放测试上游监听端口。 */
    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
    }

    /** 只装配客户端及 HTTP 编解码依赖的最小测试入口。 */
    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApplication {}
}
