package com.hub.eval.scheduler;

import java.util.concurrent.TimeUnit;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 通过现有 Redis 服务配置创建只服务推理限流和互斥的 Redisson 客户端。 */
@Profile("middleware")
@EnableScheduling
@Configuration(proxyBeanMethods = false)
public class InferenceRedisConfiguration {

    /**
     * 保持 DB、认证和 TLS 配置与评测服务连接一致。
     *
     * @param properties 当前 Spring Redis 连接配置。
     * @return 推理 Redis 客户端。
     */
    @Bean(destroyMethod = "shutdown")
    public RedissonClient inferenceRedisson(RedisProperties properties) {
        var config = new Config().setLazyInitialization(true);
        String host = properties.getHost();
        if (host.contains(":") && !host.startsWith("[")) {
            host = "[" + host + "]";
        }
        var server = config.useSingleServer()
                .setAddress((properties.getSsl().isEnabled() ? "rediss://" : "redis://") + host + ":" + properties.getPort())
                .setDatabase(properties.getDatabase())
                .setConnectionMinimumIdleSize(1)
                .setConnectionPoolSize(8)
                .setSubscriptionConnectionMinimumIdleSize(1)
                .setConnectTimeout((int) TimeUnit.SECONDS.toMillis(3))
                .setTimeout((int) TimeUnit.SECONDS.toMillis(3));
        if (properties.getUsername() != null && !properties.getUsername().isBlank()) {
            server.setUsername(properties.getUsername());
        }
        if (properties.getPassword() != null && !properties.getPassword().isBlank()) {
            server.setPassword(properties.getPassword());
        }
        return Redisson.create(config);
    }
}
