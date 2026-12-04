package com.hub.eval.analytics;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 显式启用分析库时初始化明细表并注册真实连通性检查。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "hub.analytics", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ClickHouseProperties.class)
public class ClickHouseConfiguration {

    /**
     * 创建分析库客户端，并在服务就绪前完成幂等建表。
     *
     * @param properties 当前评测服务的分析库配置。
     * @return 可执行内部查询的分析库客户端。
     */
    @Bean(initMethod = "initializeSchema")
    public ClickHouseClient clickHouseClient(ClickHouseProperties properties) {
        return new ClickHouseClient(properties);
    }

    /**
     * 使用真实查询验证分析库，不在检查中创建或修改数据。
     *
     * @param client 已完成初始化的分析库客户端。
     * @return 分析库健康检查器。
     */
    @Bean
    public HealthIndicator clickHouseHealthIndicator(ClickHouseClient client) {
        return () -> {
            try {
                return "1".equals(client.execute("SELECT 1").strip())
                        ? Health.up().build()
                        : Health.down().build();
            } catch (Exception exception) {
                return Health.down()
                        .withDetail("error", exception.getClass().getSimpleName())
                        .build();
            }
        };
    }
}
