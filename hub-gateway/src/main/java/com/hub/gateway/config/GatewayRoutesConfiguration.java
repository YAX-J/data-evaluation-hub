package com.hub.gateway.config;

import static org.springframework.cloud.gateway.support.RouteMetadataUtils.CONNECT_TIMEOUT_ATTR;
import static org.springframework.cloud.gateway.support.RouteMetadataUtils.RESPONSE_TIMEOUT_ATTR;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 按既有项目级 API 路径划分路由，保持请求路径和业务响应原样传递。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GatewayRoutesProperties.class)
public class GatewayRoutesConfiguration {

    /**
     * 先匹配加工和评测域，再由控制面承接其余公开 API；内部及管理路径不创建路由。
     *
     * @param builder 网关提供的路由构建器。
     * @param properties 经过校验的路由与超时配置。
     * @return 三个服务的确定性路由集合。
     */
    @Bean
    public RouteLocator hubRoutes(RouteLocatorBuilder builder, GatewayRoutesProperties properties) {
        return builder.routes()
                .route(
                        "hub-pipeline",
                        route ->
                                route.order(10)
                                        .path(
                                                "/api/v1/projects/{projectId}/pipelines",
                                                "/api/v1/projects/{projectId}/pipelines/**")
                                        .metadata(
                                                CONNECT_TIMEOUT_ATTR,
                                                properties.getConnectTimeoutMillis())
                                        .metadata(
                                                RESPONSE_TIMEOUT_ATTR,
                                                properties.getResponseTimeoutMillis())
                                        .uri(properties.getPipelineUri()))
                .route(
                        "hub-eval-engine",
                        route ->
                                route.order(20)
                                        .path(
                                                "/api/v1/projects/{projectId}/suts",
                                                "/api/v1/projects/{projectId}/suts/**",
                                                "/api/v1/projects/{projectId}/suites",
                                                "/api/v1/projects/{projectId}/suites/**",
                                                "/api/v1/projects/{projectId}/evaluations",
                                                "/api/v1/projects/{projectId}/evaluations/**",
                                                "/api/v1/projects/{projectId}/leaderboard",
                                                "/api/v1/projects/{projectId}/leaderboard/**",
                                                "/api/v1/projects/{projectId}/gates",
                                                "/api/v1/projects/{projectId}/gates/**",
                                                "/api/v1/projects/{projectId}/gate-results",
                                                "/api/v1/projects/{projectId}/gate-results/**",
                                                "/api/v1/projects/{projectId}/arena",
                                                "/api/v1/projects/{projectId}/arena/**")
                                        .metadata(
                                                CONNECT_TIMEOUT_ATTR,
                                                properties.getConnectTimeoutMillis())
                                        .metadata(
                                                RESPONSE_TIMEOUT_ATTR,
                                                properties.getResponseTimeoutMillis())
                                        .uri(properties.getEvalEngineUri()))
                .route(
                        "hub-control-plane",
                        route ->
                                route.order(100)
                                        .path("/api/v1/**")
                                        .metadata(
                                                CONNECT_TIMEOUT_ATTR,
                                                properties.getConnectTimeoutMillis())
                                        .metadata(
                                                RESPONSE_TIMEOUT_ATTR,
                                                properties.getResponseTimeoutMillis())
                                        .uri(properties.getControlPlaneUri()))
                .build();
    }
}
