package com.hub.controlplane.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import io.minio.GetBucketPolicyArgs;
import io.minio.GetBucketVersioningArgs;
import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import io.minio.messages.VersioningConfiguration;
import java.nio.file.Files;
import java.nio.file.Path;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 数据集专用的私有版本桶访问，所有读取固定对象版本，异常不回显地址或密钥。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class DatasetObjectStore {

    /** 可选对象客户端，未启用存储时真实业务失败关闭。 */
    private final ObjectProvider<MinioClient> clients;

    /** 可选的强类型连接参数。 */
    private final ObjectProvider<ObjectStorageProperties> configurations;

    /** 验证真实桶开启版本控制且没有匿名 Allow 策略。 */
    public void requirePrivateVersionedBucket() {
        try {
            var client = client();

            if (client.getBucketVersioning(
                                    GetBucketVersioningArgs.builder().bucket(bucket()).build())
                            .status()
                    != VersioningConfiguration.Status.ENABLED) {
                throw unavailable();
            }

            var policy =
                    client.getBucketPolicy(GetBucketPolicyArgs.builder().bucket(bucket()).build());

            if (!policy.isEmpty()) {
                var statements = new ObjectMapper().readTree(policy).path("Statement");

                if (!statements.isArray()) {
                    throw unavailable();
                }
                for (var statement : statements) {
                    if ("Allow".equals(statement.path("Effect").asText())
                            && (!statement.has("Principal")
                                    || statement.has("NotPrincipal")
                                    || statement.path("Principal").toString().contains("\"*\""))) {
                        throw unavailable();
                    }
                }
            }
        } catch (Exception exception) {
            throw unavailable();
        }
    }

    /**
     * 写入服务生成的唯一对象键并返回精确 S3 版本。
     *
     * @param key 受控对象键。
     * @param path 有界临时文件。
     * @return 非空的对象版本。
     */
    public String put(String key, Path path) {
        try (var input = Files.newInputStream(path)) {
            var response =
                    client().putObject(
                                    PutObjectArgs.builder().bucket(bucket()).object(key).stream(
                                                    input, Files.size(path), -1)
                                            .contentType("application/octet-stream")
                                            .build());

            if (response.versionId() == null || response.versionId().isBlank()) {
                throw unavailable();
            }

            return response.versionId();
        } catch (Exception exception) {
            throw unavailable();
        }
    }

    /**
     * 下载固定对象版本到临时路径，限制真实读取字节数。
     *
     * @param key 受控对象键。
     * @param version 固定版本标识。
     * @param path 服务创建的临时文件。
     * @param limit 最大允许字节。
     */
    public void download(
            String key,
            String version,
            Path path,
            long limit) {
        try (var input =
                        client().getObject(
                                        GetObjectArgs.builder()
                                                .bucket(bucket())
                                                .object(key)
                                                .versionId(version)
                                                .build());
                var output = Files.newOutputStream(path)) {
            var buffer = new byte[65536];
            long total = 0;
            int length;
            while ((length = input.read(buffer)) != -1) {
                total += length;

                if (total > limit) {
                    throw new HubException(ErrorCode.INVALID_ARGUMENT, "对象大小超过导入边界");
                }
                output.write(buffer, 0, length);
            }
        } catch (HubException exception) {
            throw exception;
        } catch (Exception exception) {
            throw unavailable();
        }
    }

    /**
     * 仅清理本次生成的精确临时对象版本，不删除同名其他版本。
     *
     * @param key 受控临时对象键。
     * @param version 本次写入版本。
     */
    public void remove(String key, String version) {
        try {
            client().removeObject(
                            RemoveObjectArgs.builder()
                                    .bucket(bucket())
                                    .object(key)
                                    .versionId(version)
                                    .build());
        } catch (Exception exception) {
            throw unavailable();
        }
    }

    /**
     * 生成不含凭证或签名的稳定存储定位。
     *
     * @param key 服务生成的对象键。
     * @return S3 URI。
     */
    public String uri(String key) {
        return "s3://" + bucket() + "/" + key;
    }

    /**
     * 生成严格归属到版本的对象目录。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param version 版本。
     * @return 受控前缀。
     */
    public String prefix(
            String project,
            String dataset,
            String version) {
        for (var id : new String[] {project, dataset, version}) {
            if (id == null || !id.matches("[A-Za-z0-9_-]{1,128}")) {
                throw new HubException(ErrorCode.INVALID_ARGUMENT, "存储资源标识不合法");
            }
        }
        return project + "/" + dataset + "/" + version + "/";
    }

    /**
     * 取已启用的共享客户端，不在调用后关闭 Spring 拥有的连接。
     *
     * @return 真实客户端。
     */
    private MinioClient client() {
        var client = clients.getIfAvailable();

        if (client == null) {
            throw unavailable();
        }

        return client;
    }

    /**
     * 读取当前服务专用桶。
     *
     * @return 已校验的桶名称。
     */
    private String bucket() {
        var configuration = configurations.getIfAvailable();

        if (configuration == null) {
            throw unavailable();
        }

        return configuration.getBucket();
    }

    /**
     * 返回不包含远程响应正文的统一存储错误。
     *
     * @return 不可用错误。
     */
    private HubException unavailable() {
        return new HubException(ErrorCode.SERVICE_UNAVAILABLE, "私有版本存储不可用");
    }
}
