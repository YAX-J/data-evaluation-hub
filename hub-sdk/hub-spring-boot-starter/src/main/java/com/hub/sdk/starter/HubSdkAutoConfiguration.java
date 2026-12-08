package com.hub.sdk.starter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.spi.sut.LocalSutHandler;
import com.hub.sdk.client.HubClient;
import jakarta.validation.Validator;
import java.time.Clock;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

/** 以独立的普通依赖包装配网关客户端和临时被测端点。 */
@AutoConfiguration
@EnableConfigurationProperties(HubSdkProperties.class)
public class HubSdkAutoConfiguration {

    /**
     * 根据受控配置选择 SDK 认证方式。
     *
     * @param properties 已绑定 SDK 设置。
     * @return 当前应用的网关客户端。
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "hub.sdk", name = "base-url")
    public HubClient hubClient(HubSdkProperties properties) {
        var builder = HubClient.builder(properties.getBaseUrl())
                .requestTimeout(properties.getRequestTimeout())
                .maxAttempts(properties.getMaxAttempts());
        if (properties.getApiToken() != null) {
            builder.apiToken(properties.getApiToken());
        }
        if (properties.getUsername() != null || properties.getPassword() != null) {
            builder.login(properties.getUsername(), properties.getPassword());
        }
        if (properties.getSessionId() != null || properties.getCsrfToken() != null) {
            builder.session(properties.getSessionId(), properties.getCsrfToken());
        }
        return builder.build();
    }

    /**
     * 仅在 Servlet 应用明确开启联调时对外注册受控路由。
     *
     * @param properties 端点配置。
     * @param handler 业务应用提供的本地被测实现。
     * @param json Spring MVC 使用的 JSON 编解码器。
     * @param validator 输出契约验证。
     * @return 临时 POST 路由。
     */
    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix = "hub.sdk.target", name = "enabled", havingValue = "true")
    public RouterFunction<ServerResponse> hubSdkTargetRoute(
            HubSdkProperties properties, LocalSutHandler handler, ObjectMapper json, Validator validator) {
        var endpoint = new LocalTargetEndpoint(properties.getTarget(), handler, json, validator, Clock.systemUTC());
        return RouterFunctions.route().POST("/hub-sdk/v1/target/predict", endpoint::predict).build();
    }
}
