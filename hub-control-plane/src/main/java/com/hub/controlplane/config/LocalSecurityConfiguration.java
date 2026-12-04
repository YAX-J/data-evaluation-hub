package com.hub.controlplane.config;

import com.hub.controlplane.controller.common.ApiExceptionHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/** 未启用数据库的调试模式只提供探活与契约，不伪造业务认证。 */
@Configuration(proxyBeanMethods = false)
@Profile("!middleware")
public class LocalSecurityConfiguration {

    /**
     * 数据库未启用时拒绝业务访问，避免框架生成默认账号或模拟成功。
     *
     * @param http 安全构建器。
     * @param errors 安全错误输出。
     * @return 调试安全边界。
     * @throws Exception 安全配置失败。
     */
    @Bean
    public SecurityFilterChain localSecurity(HttpSecurity http, ApiExceptionHandler errors)
            throws Exception {
        return http.securityMatcher("/api/**", "/internal/**")
                .csrf(csrfConfigurer -> csrfConfigurer.disable())
                .formLogin(formLoginConfigurer -> formLoginConfigurer.disable())
                .httpBasic(httpBasicConfigurer -> httpBasicConfigurer.disable())
                .requestCache(requestCacheConfigurer -> requestCacheConfigurer.disable())
                .exceptionHandling(
                        exceptionHandlingConfigurer ->
                                exceptionHandlingConfigurer
                                        .authenticationEntryPoint(
                                                (req, res, entry) ->
                                                        errors.write(
                                                                res,
                                                                503,
                                                                "SERVICE_UNAVAILABLE",
                                                                "业务服务需要启用 middleware 配置"))
                                        .accessDeniedHandler(
                                                (req, res, entry2) ->
                                                        errors.write(
                                                                res,
                                                                503,
                                                                "SERVICE_UNAVAILABLE",
                                                                "业务服务需要启用 middleware 配置")))
                .authorizeHttpRequests(
                        authorizeHttpRequestsConfigurer ->
                                authorizeHttpRequestsConfigurer.anyRequest().denyAll())
                .build();
    }
}
