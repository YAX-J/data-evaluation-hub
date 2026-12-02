package com.hub.controlplane;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.ActiveProfiles;

/** 验证真实服务入口可以独立启动，并提供探活和 OpenAPI 描述。 */
@SpringBootTest(classes = HubControlPlaneApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class ApplicationStartupTest {

    /** 指向当前服务随机端口的测试客户端。 */
    private final TestRestTemplate client;

    /**
     * 接收当前测试服务的 HTTP 客户端。
     *
     * @param client Spring 测试容器提供的客户端。
     */
    @Autowired
    ApplicationStartupTest(TestRestTemplate client) {
        this.client = client;
    }

    /** 验证独立入口已加载 HTTP 和健康检查组件，不依赖 Nacos 才能启动。 */
    @Test
    void startsIndependentlyAndExposesHealth() {
        var response = client.getForEntity("/actuator/health", String.class);
        org.junit.jupiter.api.Assertions.assertEquals(200, response.getStatusCode().value());
        org.junit.jupiter.api.Assertions.assertTrue(response.getBody().contains("\"status\":\"UP\""));
    }

    /** 验证 OpenAPI 描述可以从真实服务访问，不伪造尚未实现的业务接口。 */
    @Test
    void exposesOpenApiDescription() {
        var response = client.getForEntity("/v3/api-docs", String.class);
        org.junit.jupiter.api.Assertions.assertEquals(200, response.getStatusCode().value());
        org.junit.jupiter.api.Assertions.assertTrue(response.getBody().contains("\"openapi\""));
    }
}
