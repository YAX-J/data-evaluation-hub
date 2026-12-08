package com.hub.clients.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import feign.RequestTemplate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 验证内部 Feign 调用自动携带调用方标识，且拦截器不接触任何密钥。 */
class HubClientsAutoConfigurationTest {

    /**
     * 配置服务标识后，所有内部调用都注入 {@code X-Hub-Service}。
     */
    @Test
    void injectsConfiguredCallerHeader() {
        var properties = new HubInternalProperties();
        properties.setServiceId("hub-pipeline");
        var interceptor = new HubClientsAutoConfiguration().internalServiceHeaderInterceptor(properties);
        var template = new RequestTemplate();

        interceptor.apply(template);

        assertEquals(
                List.of("hub-pipeline"),
                List.copyOf(template.headers().get(HubClientsAutoConfiguration.SERVICE_HEADER)));
        assertFalse(
                template.headers().containsKey("X-Hub-Service-Token"));
    }

    /**
     * 未配置服务标识时不伪造调用方头，由控制面按未知调用方拒绝。
     */
    @Test
    void omitsHeaderWithoutConfiguredServiceId() {
        var interceptor = new HubClientsAutoConfiguration()
                .internalServiceHeaderInterceptor(new HubInternalProperties());
        var template = new RequestTemplate();

        interceptor.apply(template);

        assertTrue(template.headers().isEmpty());
    }
}
