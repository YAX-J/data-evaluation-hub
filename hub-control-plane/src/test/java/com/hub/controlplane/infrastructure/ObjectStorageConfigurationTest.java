package com.hub.controlplane.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import io.minio.BucketExistsArgs;
import io.minio.GetBucketVersioningArgs;
import io.minio.MinioClient;
import io.minio.messages.VersioningConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** 对象存储就绪检查测试，验证桶及版本控制是接入前置条件。 */
class ObjectStorageConfigurationTest {

    /** 验证配置开关与字段绑定能创建真实 SDK 客户端，关闭时不要求远程连接参数。 */
    @Test
    void bindsEnabledClientWithoutRequiringStorageForDisabledMode() {
        var runner =
                new ApplicationContextRunner()
                        .withUserConfiguration(ObjectStorageConfiguration.class);
        runner.run(
                context -> assertNull(context.getBeanProvider(MinioClient.class).getIfAvailable()));
        runner.withPropertyValues(
                        "hub.object-storage.enabled=true",
                        "hub.object-storage.endpoint=http://127.0.0.1:9000",
                        "hub.object-storage.access-key=tester",
                        "hub.object-storage.secret-key=fake-secret")
                .run(
                        context -> {
                            assertNotNull(context.getBean(MinioClient.class));
                            assertEquals(
                                    "hub-datasets",
                                    context.getBean(ObjectStorageProperties.class).getBucket());
                        });
    }

    /**
     * 验证存在且启用版本控制的桶被识别为可用。
     *
     * @throws Exception 测试桩配置失败时由测试框架报告。
     */
    @Test
    void acceptsExistingVersionedBucket() throws Exception {
        var client = mock(MinioClient.class);
        when(client.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
                .thenReturn(
                        new VersioningConfiguration(VersioningConfiguration.Status.ENABLED, null));
        var health =
                new ObjectStorageConfiguration()
                        .objectStorageHealthIndicator(client, properties())
                        .health();
        assertEquals(Status.UP, health.getStatus());
    }

    /**
     * 验证桶不存在时仅返回不可用，不自动创建或修改远程资源。
     *
     * @throws Exception 测试桩调用失败时由测试框架报告。
     */
    @Test
    void rejectsMissingBucketWithoutProvisioningIt() throws Exception {
        var client = mock(MinioClient.class);
        when(client.bucketExists(any(BucketExistsArgs.class))).thenReturn(false);
        var health =
                new ObjectStorageConfiguration()
                        .objectStorageHealthIndicator(client, properties())
                        .health();
        assertEquals(Status.DOWN, health.getStatus());
        verify(client).bucketExists(any(BucketExistsArgs.class));
        verifyNoMoreInteractions(client);
    }

    /**
     * 验证暂停版本控制的桶不会被误报为可用于不可变数据的存储。
     *
     * @throws Exception 测试桩配置失败时由测试框架报告。
     */
    @Test
    void rejectsSuspendedVersioning() throws Exception {
        var client = mock(MinioClient.class);
        when(client.bucketExists(any(BucketExistsArgs.class))).thenReturn(true);
        when(client.getBucketVersioning(any(GetBucketVersioningArgs.class)))
                .thenReturn(
                        new VersioningConfiguration(
                                VersioningConfiguration.Status.SUSPENDED, null));
        assertEquals(
                Status.DOWN,
                new ObjectStorageConfiguration()
                        .objectStorageHealthIndicator(client, properties())
                        .health()
                        .getStatus());
    }

    /**
     * 验证异常内容中的远程错误和假凭证不会进入健康详情。
     *
     * @throws Exception 测试桩配置失败时由测试框架报告。
     */
    @Test
    void hidesRemoteFailureDetailsAndSecrets() throws Exception {
        var client = mock(MinioClient.class);
        when(client.bucketExists(any(BucketExistsArgs.class)))
                .thenThrow(new IllegalStateException("fake-secret"));
        var health =
                new ObjectStorageConfiguration()
                        .objectStorageHealthIndicator(client, properties())
                        .health();
        assertEquals(Status.DOWN, health.getStatus());
        assertFalse(health.toString().contains("fake-secret"));
        assertFalse(properties().toString().contains("fake-secret"));
    }

    /**
     * 创建不包含真实远程地址的测试配置。
     *
     * @return 使用固定假凭证的存储配置。
     */
    private ObjectStorageProperties properties() {
        var properties = new ObjectStorageProperties();
        properties.setEndpoint("http://127.0.0.1:9000");
        properties.setAccessKey("tester");
        properties.setSecretKey("fake-secret");
        properties.setBucket("hub-datasets");

        return properties;
    }
}
