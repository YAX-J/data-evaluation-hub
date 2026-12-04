package com.hub.gateway;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

/** 验证网关的服务名路由真正使用负载均衡，并保留无实例时的失败语义。 */
@SpringBootTest(
        classes = HubGatewayApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "hub.gateway.pipeline-uri=lb://hub-pipeline",
            "hub.gateway.eval-engine-uri=lb://missing-evaluation-service"
        })
@ActiveProfiles("local")
class GatewayDiscoveryIntegrationTest {

    /** 注册到测试发现客户端的真实 HTTP 上游。 */
    private static final HttpServer UPSTREAM = startUpstream();

    /** 连接当前随机端口网关的客户端。 */
    private final WebTestClient client;

    /**
     * 接收当前网关的 HTTP 测试客户端。
     *
     * @param client Spring 测试容器提供的客户端。
     */
    @Autowired
    GatewayDiscoveryIntegrationTest(WebTestClient client) {
        this.client = client;
    }

    /**
     * 通过标准 SimpleDiscoveryClient 注册实例，独立验证 lb 路由能力。
     *
     * @param registry 当前测试环境的动态配置注册器。
     */
    @DynamicPropertySource
    static void registerInstance(DynamicPropertyRegistry registry) {
        registry.add(
                "spring.cloud.discovery.client.simple.instances.hub-pipeline[0].uri",
                () -> "http://127.0.0.1:" + UPSTREAM.getAddress().getPort());
    }

    /** 验证服务名解析得到实例后，仍然保留原始项目路径。 */
    @Test
    void resolvesServiceNameBeforeForwarding() {
        client.get()
                .uri("/api/v1/projects/p/pipelines")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.path")
                .isEqualTo("/api/v1/projects/p/pipelines");
    }

    /** 验证没有可用实例时返回 503，而不是伪造成功或退回其他服务。 */
    @Test
    void failsWhenTheTargetHasNoInstances() {
        client.get().uri("/api/v1/projects/p/evaluations").exchange().expectStatus().isEqualTo(503);
    }

    /**
     * 启动供服务名解析测试使用的本地上游。
     *
     * @return 监听随机端口的 HTTP 服务。
     */
    private static HttpServer startUpstream() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(
                    "/",
                    exchange -> {
                        byte[] response =
                                ("{\"path\":\"" + exchange.getRequestURI().getPath() + "\"}")
                                        .getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, response.length);

                        try (var output = exchange.getResponseBody()) {
                            output.write(response);
                        }
                    });
            server.start();

            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("无法启动服务发现测试上游", exception);
        }
    }

    /** 释放服务发现测试的本地端口。 */
    @AfterAll
    static void stopUpstream() {
        UPSTREAM.stop(0);
    }
}
