package com.hub.clients.config;

import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.clients.eval.EvaluationClient;
import com.hub.clients.pipeline.PipelineClient;
import feign.RequestInterceptor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;

/** 按需装配内部客户端；关闭时不会创建代理或强制要求服务发现环境。 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "hub.clients", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(HubInternalProperties.class)
@EnableFeignClients(
        clients = {ControlPlaneClient.class, PipelineClient.class, EvaluationClient.class})
public class HubClientsAutoConfiguration {

    /** 调用方服务标识请求头名称。 */
    public static final String SERVICE_HEADER = "X-Hub-Service";

    /**
     * 为所有内部 Feign 调用注入调用方标识，避免每个业务方法重复传递。
     *
     * <p>凭证仍由各方法显式参数传递，本拦截器不读取、不生成也不记录任何密钥。
     *
     * @param properties 当前服务的内部身份配置。
     * @return Feign 请求拦截器。
     */
    @Bean
    public RequestInterceptor internalServiceHeaderInterceptor(HubInternalProperties properties) {
        return template -> {
            String serviceId = properties.getServiceId();

            if (serviceId != null && !serviceId.isBlank()) {
                template.header(SERVICE_HEADER, serviceId);
            }
        };
    }
}
