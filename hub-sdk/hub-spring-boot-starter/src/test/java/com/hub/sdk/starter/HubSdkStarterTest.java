package com.hub.sdk.starter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.spi.sut.LocalSutHandler;
import com.hub.core.vo.sut.LocalSutResult;
import com.hub.sdk.client.HubClient;
import jakarta.validation.Validation;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.function.ServerRequest;

/** 验证 Starter 自动发现的 MVC 路由、令牌隔离和临时授权。 */
@SpringBootTest(classes = HubSdkStarterTest.TestApp.class, properties = {
    "hub.sdk.target.enabled=true",
    "hub.sdk.target.token=temporary-starter-test-credential-0123456789"
})
@AutoConfigureMockMvc
class HubSdkStarterTest {

    /** 固定测试凭证，未绑定任何真实部署。 */
    private static final String TOKEN = "temporary-starter-test-credential-0123456789";

    /** 实际路由。 */
    private static final String ENDPOINT = "/hub-sdk/v1/target/predict";

    /** Boot MVC 的 HTTP 入口。 */
    @Autowired
    private MockMvc mvc;

    /**
     * 无效凭证拒绝预测，正确凭证返回业务输出和结构化观测。
     *
     * @throws Exception MockMvc 请求失败。
     */
    @Test
    void authenticatesConfiguredTarget() throws Exception {
        mvc.perform(post(ENDPOINT).contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"hello\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"));
        mvc.perform(post(ENDPOINT).header(HttpHeaders.AUTHORIZATION, "Bearer wrong")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"hello\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(ENDPOINT).header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"hello\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.output.text").value("hello"))
                .andExpect(jsonPath("$.trace[0].tool").value("lookup")).andExpect(jsonPath("$.inputTokens").value(3));
        mvc.perform(post(ENDPOINT).header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content("[]"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(ENDPOINT).header(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"" + TOKEN + "\"}"))
                .andExpect(status().isBadGateway());
    }

    /** 网关配置自动创建 SDK 客户端，业务应用无需开启本地推理服务。 */
    @Test
    void assemblesClientFromPropertiesWithoutTarget() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(HubSdkAutoConfiguration.class))
                .withPropertyValues("hub.sdk.base-url=http://127.0.0.1:8080", "hub.sdk.session-id=fixture")
                .run(context -> {
                    assertTrue(context.containsBean("hubClient"));
                    assertEquals(1, context.getBeansOfType(HubClient.class).size());
                    assertFalse(context.containsBean("hubSdkTargetRoute"));
                });
    }

    /** 联调窗口过期后拒绝调用业务实现。 */
    @Test
    void expiresTargetWithoutCallingModel() {
        var timeCalls = new AtomicInteger();
        var clock = new Clock() {
            /** {@inheritDoc} */
            @Override
            public ZoneId getZone() {
                return ZoneId.of("UTC");
            }

            /** {@inheritDoc} */
            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            /** {@inheritDoc} */
            @Override
            public Instant instant() {
                return Instant.EPOCH.plus(Duration.ofSeconds(timeCalls.getAndIncrement() * 61L));
            }
        };
        var options = new HubSdkProperties.Target();
        options.setToken(TOKEN);
        options.setTtl(Duration.ofMinutes(1));
        var invocation = new AtomicInteger();
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var endpoint = new LocalTargetEndpoint(options, payload -> {
                invocation.incrementAndGet();
                return LocalSutResult.builder().output(payload).build();
            }, new ObjectMapper(), factory.getValidator(), clock);
            var request = new MockHttpServletRequest("POST", ENDPOINT);
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + TOKEN);
            assertEquals(410, endpoint.predict(ServerRequest.create(request, List.of())).statusCode().value());
            assertEquals(0, invocation.get());
        }
    }

    /** 模拟只通过公开契约提供模型 Bean 的宿主应用。 */
    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class TestApp {

        /**
         * 配置最小可用的业务模型。
         *
         * @return 测试被测对象。
         */
        @Bean
        LocalSutHandler localFixture() {
            return input -> LocalSutResult.builder()
                    .output(Map.of("text", input.get("query")))
                    .trace(List.of(Map.of("tool", "lookup")))
                    .inputTokens(3L)
                    .build();
        }
    }
}
