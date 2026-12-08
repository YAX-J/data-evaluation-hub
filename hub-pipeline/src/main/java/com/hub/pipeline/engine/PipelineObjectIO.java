package com.hub.pipeline.engine;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.dataset.DatasetShard;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.infra.security.PipelinePrivacyProof;
import com.hub.pipeline.contract.DataSampleService;
import com.hub.pipeline.entity.pipeline.PipelineShardEntity;
import com.hub.pipeline.infrastructure.ObjectStorageProperties;
import io.minio.CopyObjectArgs;
import io.minio.CopySource;
import io.minio.GetObjectArgs;
import io.minio.ListObjectsArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.apache.parquet.avro.AvroParquetReader;
import org.apache.parquet.avro.AvroParquetWriter;
import org.apache.parquet.conf.PlainParquetConfiguration;
import org.apache.parquet.hadoop.ParquetFileWriter;
import org.apache.parquet.hadoop.metadata.CompressionCodecName;
import org.apache.parquet.io.LocalInputFile;
import org.apache.parquet.io.LocalOutputFile;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/** 加工服务独立读写真实 Parquet 与精确对象版本，所有调用路径由运行及节点生成。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class PipelineObjectIO {

    /** 与控制面规范分片兼容，并额外保留逐样本源版本血缘。 */
    private static final Schema SCHEMA =
            new Schema.Parser()
                    .parse(
                            """
                                {\"type\":\"record\",\"name\":\"hub_sample\",\"fields\":[
                                  {\"name\":\"id\",\"type\":\"string\"},{\"name\":\"modality\",\"type\":\"string\"},
                                  {\"name\":\"split\",\"type\":\"string\"},{\"name\":\"payload\",\"type\":\"string\"},
                                  {\"name\":\"tags\",\"type\":\"string\"},{\"name\":\"source_lineage\",\"type\":\"string\",\"default\":\"[]\"}]}
                                \
                                """);

    /** 已装配私有对象连接，不向算子暴露客户端。 */
    private final MinioClient client;

    /** 当前服务节点分片桶。 */
    private final ObjectStorageProperties properties;

    /** 标准数据序列化。 */
    private final ObjectMapper json;

    /** 对真实输入生成或验证稳定样本指纹。 */
    private final DataSampleService samples;

    /**
     * 流式读取固定版本的一个有界分片，临时文件随调用结束删除。
     *
     * @param bucket 已授权目录指定的私有桶。
     * @param shard 固定对象版本。
     * @param inputVersionId 缺少逐样本血缘时补充的固定输入。
     * @param consumer 单条消费回调。
     */
    public void read(
            String bucket,
            PipelineShardEntity shard,
            String inputVersionId,
            Consumer<DataSample> consumer) {
        read(bucket, shard, inputVersionId, consumer, false);
    }

    /**
     * 读取精确对象分片并按需计算字节指纹，签名使用与样本读取相同的临时文件。
     *
     * @param bucket 受控私有桶。
     * @param shard 精确对象版本。
     * @param inputVersionId 固定血缘输入。
     * @param consumer 标准样本消费回调。
     * @param fingerprint 是否需要为终点覆盖生成内容摘要。
     * @return 分片摘要，不需要时为空。
     */
    public String read(
            String bucket,
            PipelineShardEntity shard,
            String inputVersionId,
            Consumer<DataSample> consumer,
            boolean fingerprint) {
        Path path = null;

        try {
            path = Files.createTempFile("hub-pipeline-read-", ".parquet");

            try (var input =
                            client.getObject(
                                    GetObjectArgs.builder()
                                            .bucket(bucket)
                                            .object(shard.getObjectKey())
                                            .versionId(shard.getObjectVersionId())
                                            .build());
                    var output = Files.newOutputStream(path)) {
                var buffer = new byte[65536];
                long size = 0;
                int length;
                while ((length = input.read(buffer)) != -1) {
                    size += length;

                    if (size > 128L * 1024 * 1024) {
                        throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_SHARD_LIMIT");
                    }
                    output.write(buffer, 0, length);
                }
                if (size != shard.getStorageBytes()) {
                    throw new HubException(ErrorCode.CONFLICT, "PIPELINE_SHARD_SIZE_MISMATCH");
                }
            }

            try (var reader =
                    AvroParquetReader.<GenericRecord>builder(
                                    new LocalInputFile(path), new PlainParquetConfiguration())
                            .withDataModel(GenericData.get())
                            .build()) {
                GenericRecord record;
                int count = 0;
                while ((record = reader.read()) != null) {
                    if (++count > 1000) {
                        throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_SHARD_LIMIT");
                    }

                    Map<String, Object> payload =
                            json.readValue(
                                    record.get("payload").toString(),
                                    new TypeReference<Map<String, Object>>() {});
                    List<String> tags =
                            json.readValue(
                                    record.get("tags").toString(),
                                    new TypeReference<List<String>>() {});
                    List<String> lineage =
                            record.getSchema().getField("source_lineage") == null
                                    ? List.of(inputVersionId)
                                    : json.readValue(
                                            record.get("source_lineage").toString(),
                                            new TypeReference<List<String>>() {});
                    consumer.accept(
                            samples.create(
                                    new DataSample(
                                            record.get("id").toString(),
                                            Modality.valueOf(record.get("modality").toString()),
                                            DataSplit.valueOf(record.get("split").toString()),
                                            lineage,
                                            tags,
                                            payload,
                                            null)));
                }
                if (count != shard.getSampleCount()) {
                    throw new HubException(ErrorCode.CONFLICT, "PIPELINE_SHARD_COUNT_MISMATCH");
                }
            }

            return fingerprint ? PipelinePrivacyProof.fingerprint(path) : null;
        } catch (HubException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "PIPELINE_STORAGE_UNAVAILABLE");
        } finally {
            if (path != null) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    /* 随机临时路径不写入日志。 */
                }
            }
        }
    }

    /**
     * 将实际节点结果编码为全新 Parquet 分片并返回精确对象版本。
     *
     * @param projectId 项目。
     * @param runId 固定运行。
     * @param nodeId 固定节点。
     * @param index 当前节点连续分片序号。
     * @param values 至多一千条同分区真实输出。
     * @return 已写入对象目录。
     */
    public PipelineShardEntity write(
            String projectId,
            String runId,
            String nodeId,
            int index,
            List<DataSample> values) {
        if (values.isEmpty() || values.size() > 1000) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_BATCH_LIMIT");
        }

        Path path = null;

        try {
            path = Files.createTempFile("hub-pipeline-write-", ".parquet");

            try (var writer =
                    AvroParquetWriter.<GenericRecord>builder(new LocalOutputFile(path))
                            .withConf(new PlainParquetConfiguration())
                            .withSchema(SCHEMA)
                            .withDataModel(GenericData.get())
                            .withWriteMode(ParquetFileWriter.Mode.OVERWRITE)
                            .withCompressionCodec(CompressionCodecName.UNCOMPRESSED)
                            .withRowGroupSize(8 * 1024 * 1024)
                            .withPageSize(65536)
                            .withDictionaryEncoding(false)
                            .build()) {
                long bytes = 0;
                for (var value : values) {
                    var payload = json.writeValueAsString(value.getPayload());
                    int payloadBytes = payload.getBytes(StandardCharsets.UTF_8).length;
                    bytes += payloadBytes;

                    if (bytes > 8L * 1024 * 1024 || payloadBytes > 1048576) {
                        throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_BATCH_LIMIT");
                    }

                    var record = new GenericData.Record(SCHEMA);
                    record.put("id", value.getSampleId());
                    record.put("modality", value.getModality().name());
                    record.put("split", value.getSplit().name());
                    record.put("payload", payload);
                    record.put("tags", json.writeValueAsString(value.getTags()));
                    record.put("source_lineage", json.writeValueAsString(value.getSourceLineage()));
                    writer.write(record);
                }
            }
            var key =
                    "pipeline-staging/"
                            + projectId
                            + "/"
                            + runId
                            + "/"
                            + nodeId
                            + "/"
                            + UUID.randomUUID()
                            + ".parquet";
            var size = Files.size(path);

            try (var input = Files.newInputStream(path)) {
                var result =
                        client.putObject(
                                PutObjectArgs.builder()
                                        .bucket(properties.getBucket())
                                        .object(key)
                                        .stream(input, size, -1)
                                        .contentType("application/vnd.apache.parquet")
                                        .build());

                if (result.versionId() == null) {
                    throw new HubException(
                            ErrorCode.SERVICE_UNAVAILABLE, "PIPELINE_VERSIONED_BUCKET_REQUIRED");
                }

                return new PipelineShardEntity(
                        projectId,
                        runId,
                        nodeId,
                        index,
                        key,
                        result.versionId(),
                        values.size(),
                        size);
            }
        } catch (HubException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "PIPELINE_STORAGE_UNAVAILABLE");
        } finally {
            if (path != null) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    /* 不泄露随机本机路径。 */
                }
            }
        }
    }

    /**
     * 将已提交最终节点分片复制到当前控制面租约的全新输出路径。
     *
     * @param shard 本运行已提交的精确分片。
     * @param bucket 控制面授权的目标桶。
     * @param key 当前代次生成的新版本对象键。
     * @return 控制面可校验的真实分片定位。
     */
    public DatasetShard copy(
            PipelineShardEntity shard,
            String bucket,
            String key) {
        try {
            var result =
                    client.copyObject(
                            CopyObjectArgs.builder()
                                    .bucket(bucket)
                                    .object(key)
                                    .source(
                                            CopySource.builder()
                                                    .bucket(properties.getBucket())
                                                    .object(shard.getObjectKey())
                                                    .versionId(shard.getObjectVersionId())
                                                    .build())
                                    .build());

            if (result.versionId() == null) {
                throw new IllegalStateException();
            }

            return new DatasetShard(
                    shard.getIndex(),
                    key,
                    result.versionId(),
                    shard.getSampleCount(),
                    shard.getStorageBytes());
        } catch (Exception exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "PIPELINE_STORAGE_UNAVAILABLE");
        }
    }

    /**
     * 上传仅含固定目录元数据的实际输出清单。
     *
     * @param bucket 控制面授权桶。
     * @param key 本运行版本目录下的新键。
     * @param manifest 本次实际产物元数据。
     * @return 清单实际字节数。
     */
    public long manifest(
            String bucket,
            String key,
            Object manifest) {
        try {
            var bytes = json.writeValueAsBytes(manifest);

            try (var input = new ByteArrayInputStream(bytes)) {
                client.putObject(
                        PutObjectArgs.builder().bucket(bucket).object(key).stream(
                                        input, bytes.length, -1)
                                .contentType("application/json")
                                .build());
            }

            return bytes.length;
        } catch (Exception exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "PIPELINE_STORAGE_UNAVAILABLE");
        }
    }

    /**
     * 返回本服务固定暂存桶，不向外部接口暴露访问凭证。
     *
     * @return 固定桶名。
     */
    public String bucket() {
        return properties.getBucket();
    }

    /**
     * 计算同身份样本的完整语义摘要，供节点输入汇合与输出去重，不存储正文。
     *
     * @param sample 已经规范化的不可变样本。
     * @return 稳定 SHA-256。
     */
    public String signature(DataSample sample) {
        try {
            var text =
                    sample.getContentHash()
                            + "\n"
                            + sample.getSplit().name()
                            + "\n"
                            + json.writeValueAsString(sample.getTags())
                            + "\n"
                            + json.writeValueAsString(sample.getSourceLineage());
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_INVALID_SAMPLE");
        }
    }

    /**
     * 获取待提交清单实际字节数，用于写入任何最终产物前核对预算。
     *
     * @param value 有界目录清单。
     * @return 编码字节数。
     */
    public long manifestSize(Object value) {
        try {
            return json.writeValueAsBytes(value).length;
        } catch (Exception exception) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_INVALID_MANIFEST");
        }
    }

    /**
     * 只清理未能提交数据库目录的精确新对象版本。
     *
     * @param shard 本次刚上传且已经确认未提交的分片。
     */
    public void remove(PipelineShardEntity shard) {
        try {
            client.removeObject(
                    RemoveObjectArgs.builder()
                            .bucket(properties.getBucket())
                            .object(shard.getObjectKey())
                            .versionId(shard.getObjectVersionId())
                            .build());
        } catch (Exception ignored) {
            /* 保留失败对象供终态清理，不扩大删除范围。 */
        }
    }

    /**
     * 清理本运行精确命名空间的所有暂存对象版本，只有已确认终态后才调用。
     *
     * @param projectId 项目。
     * @param runId 已确认终态运行。
     */
    public void cleanup(String projectId, String runId) {
        var prefix = "pipeline-staging/" + projectId + "/" + runId + "/";

        try {
            for (var result :
                    client.listObjects(
                            ListObjectsArgs.builder()
                                    .bucket(properties.getBucket())
                                    .prefix(prefix)
                                    .includeVersions(true)
                                    .recursive(true)
                                    .build())) {
                var value = result.get();

                if (value.objectName().startsWith(prefix)) {
                    client.removeObject(
                            RemoveObjectArgs.builder()
                                    .bucket(properties.getBucket())
                                    .object(value.objectName())
                                    .versionId(value.versionId())
                                    .build());
                }
            }
        } catch (Exception ignored) {
            /* 暂存清理失败不改变已提交的终态及真实产物。 */
        }
    }
}
