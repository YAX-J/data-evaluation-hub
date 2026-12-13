package com.hub.controlplane.database;

import com.hub.controlplane.infrastructure.DatasetObjectStore;
import com.hub.controlplane.infrastructure.ObjectStorageProperties;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.RemoveBucketArgs;
import io.minio.SetBucketVersioningArgs;
import io.minio.messages.VersioningConfiguration;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/** 为演练创建私有版本桶，只清理本实例成功写入并取得版本号的对象。 */
final class RecoveryBucket implements AutoCloseable {

    /** 两个桶共用的本机连接，生命周期由演练负责。 */
    private final MinioClient client;

    /** 使用生产代码执行强制版本读写和访问策略检查。 */
    final DatasetObjectStore store;

    /** 只保存精确版本的清理操作，不扫描或批量清空桶。 */
    private final List<Runnable> cleanup = new ArrayList<>();

    /**
     * 创建随机桶，创建失败时不接管同名资源。
     *
     * @param client 本机连接。
     * @throws Exception 建桶失败。
     */
    RecoveryBucket(MinioClient client) throws Exception {
        this.client = client;
        var properties = new ObjectStorageProperties();
        properties.setBucket("hub-dr-" + UUID.randomUUID());
        var beans = new StaticListableBeanFactory();
        beans.addBean("client", client);
        beans.addBean("properties", properties);
        store = new DatasetObjectStore(
                beans.getBeanProvider(MinioClient.class),
                beans.getBeanProvider(ObjectStorageProperties.class));
        client.makeBucket(MakeBucketArgs.builder().bucket(store.bucket()).build());
    }

    /**
     * 在已进入自动清理范围后配置并检查版本策略。
     *
     * @throws Exception 配置失败或桶不私有。
     */
    void enableVersioning() throws Exception {
        client.setBucketVersioning(
                SetBucketVersioningArgs.builder()
                        .bucket(store.bucket())
                        .config(new VersioningConfiguration(VersioningConfiguration.Status.ENABLED, null))
                        .build());
        store.requirePrivateVersionedBucket();
    }

    /**
     * 写入文件并登记对应的清理操作。
     *
     * @param key 本次对象键。
     * @param file 合成数据。
     * @return 存储服务生成的版本号。
     */
    String put(String key, Path file) {
        var version = store.put(key, file);
        cleanup.add(() -> store.remove(key, version));
        return version;
    }

    /**
     * 清除自有版本，若桶仍有其他对象则让删桶失败。
     *
     * @throws Exception 临时桶未清理成功。
     */
    @Override
    public void close() throws Exception {
        cleanup.forEach(Runnable::run);
        client.removeBucket(RemoveBucketArgs.builder().bucket(store.bucket()).build());
    }
}
