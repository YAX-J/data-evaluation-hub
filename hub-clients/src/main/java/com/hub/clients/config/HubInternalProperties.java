package com.hub.clients.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 内部调用客户端的服务身份配置，由 Feign 拦截器注入调用方头。 */
@Data
@ConfigurationProperties("hub.internal")
public class HubInternalProperties {

    /** 当前服务标识，必须是控制面允许的 {@code hub-pipeline} 或 {@code hub-eval-engine}。 */
    private String serviceId;
}
