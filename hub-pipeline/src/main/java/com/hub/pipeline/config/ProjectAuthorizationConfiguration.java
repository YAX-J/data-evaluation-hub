package com.hub.pipeline.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.infra.security.AuthorizationProperties;
import com.hub.infra.security.ProjectAuthorizationFilter;
import com.hub.infra.security.ProjectPermissionResolver;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/** 注册共享项目授权过滤器，保持仅对 API 路径进行会话与项目权限校验。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuthorizationProperties.class)
public class ProjectAuthorizationConfiguration {

    /**
     * 注册共享授权过滤器并保持原有执行优先级与 API 生效范围。
     *
     * @param properties 受控服务身份配置。
     * @param clients 可选控制面客户端。
     * @param mapper 安全错误 JSON 编解码。
     * @param resolver 本服务的路径权限映射。
     * @return 过滤器注册。
     */
    @Bean
    public FilterRegistrationBean<ProjectAuthorizationFilter> projectAuthorizationFilterRegistration(
            AuthorizationProperties properties,
            ObjectProvider<ControlPlaneClient> clients,
            ObjectMapper mapper,
            ProjectPermissionResolver resolver) {
        var registration = new FilterRegistrationBean<>(
                new ProjectAuthorizationFilter(properties, clients, mapper, resolver));
        registration.addUrlPatterns("/api/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);

        return registration;
    }

    /**
     * 流水线所有读操作要求项目读取权限，写操作要求加工写入权限。
     *
     * @return 流水线权限解析策略。
     */
    @Bean
    public ProjectPermissionResolver pipelineProjectPermissionResolver() {
        return new PipelineProjectPermissionResolver();
    }
}
