package com.hub.controlplane.infrastructure;

import java.time.Duration;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.core.KafkaAdmin;

/** 显式连接中间件时检查 Kafka 集群元数据，不创建主题或发送业务消息。 */
@Configuration(proxyBeanMethods = false)
@Profile("middleware")
public class KafkaConnectivityConfiguration {

    /**
     * 复用一个元数据客户端，限制服务不可达时的等待时间。
     *
     * @param admin Spring Boot 装配的 Kafka 管理配置。
     * @return 当前服务专用的元数据客户端。
     */
    @Bean(destroyMethod = "")
    public AdminClient kafkaConnectivityClient(KafkaAdmin admin) {
        var config = new HashMap<String, Object>(admin.getConfigurationProperties());
        config.put("request.timeout.ms", 3000);
        config.put("default.api.timeout.ms", 5000);

        return AdminClient.create(config);
    }

    /**
     * 在容器关闭时限时释放连接和后台线程。
     *
     * @param client 当前服务专用的元数据客户端。
     * @return 由 Spring 在销毁时调用的清理回调。
     */
    @Bean
    public DisposableBean kafkaConnectivityCleanup(AdminClient client) {
        return () -> client.close(Duration.ofSeconds(3));
    }

    /**
     * 验证集群至少有一个可见节点，异常响应只保留错误类型。
     *
     * @param client 当前服务复用的 Kafka 元数据客户端。
     * @return 集群真实可用性检查器。
     */
    @Bean
    public HealthIndicator kafkaHealthIndicator(AdminClient client) {
        return () -> {
            try {
                return client.describeCluster().nodes().get(3, TimeUnit.SECONDS).isEmpty()
                        ? Health.down().build()
                        : Health.up().build();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return Health.down().withDetail("error", "InterruptedException").build();
            } catch (Exception exception) {
                return Health.down()
                        .withDetail("error", exception.getClass().getSimpleName())
                        .build();
            }
        };
    }
}
