package com.hub.controlplane.infrastructure;

import io.minio.BucketExistsArgs;
import io.minio.GetBucketVersioningArgs;
import io.minio.MinioClient;
import io.minio.messages.VersioningConfiguration;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 按配置装配对象存储客户端；启动和健康检查不会创建、公开或修改已有桶。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "hub.object-storage", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ObjectStorageProperties.class)
public class ObjectStorageConfiguration {

    /**
     * 创建当前服务专用的 S3 兼容客户端，限制网络等待时间。
     *
     * @param properties 已校验的地址与服务凭证。
     * @return 访问已有对象存储的客户端。
     */
    @Bean
    public MinioClient objectStorageClient(ObjectStorageProperties properties) {
        var client =
                MinioClient.builder()
                        .endpoint(properties.getEndpoint())
                        .credentials(properties.getAccessKey(), properties.getSecretKey())
                        .build();
        client.setTimeout(3000, 10000, 10000);

        return client;
    }

    /**
     * 检查专用桶存在且已启用版本控制，不把错误细节或凭证暴露到健康响应。
     *
     * @param client 当前服务使用的对象存储客户端。
     * @param properties 当前服务的桶配置。
     * @return 对象存储真实可用性检查器。
     */
    @Bean
    public HealthIndicator objectStorageHealthIndicator(
            MinioClient client,
            ObjectStorageProperties properties) {
        return () -> {
            try {
                if (!client.bucketExists(
                        BucketExistsArgs.builder().bucket(properties.getBucket()).build())) {
                    return Health.down().withDetail("reason", "Bucket is not provisioned").build();
                }

                var versioning =
                        client.getBucketVersioning(
                                GetBucketVersioningArgs.builder()
                                        .bucket(properties.getBucket())
                                        .build());

                if (versioning.status() != VersioningConfiguration.Status.ENABLED) {
                    return Health.down()
                            .withDetail("reason", "Bucket versioning is required")
                            .build();
                }

                return Health.up().build();
            } catch (Exception exception) {
                return Health.down()
                        .withDetail("error", exception.getClass().getSimpleName())
                        .build();
            }
        };
    }
}
