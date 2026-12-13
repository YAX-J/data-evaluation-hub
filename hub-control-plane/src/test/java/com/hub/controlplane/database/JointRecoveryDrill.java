package com.hub.controlplane.database;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.controlplane.service.dataset.DatasetFiles;
import com.hub.controlplane.service.task.TaskRules;
import com.hub.core.bo.dataset.DatasetShard;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.vo.dataset.DatasetSampleVO;
import io.minio.MinioClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 仅由 Invoke-JointRecovery.ps1 显式执行，常规单测不创建外部资源。 */
class JointRecoveryDrill {

    /** 每次演练重新分配，归档和恢复回读文件互不覆盖。 */
    @TempDir
    Path temp;

    /** 严格拒绝 FINAL 结果中出现第二条记录。 */
    private final ObjectMapper json = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /** 与控制面共用标准样本指纹及 Parquet 编解码。 */
    private final DatasetSampleConverter converter = new DatasetSampleConverter();

    /** 实际分片读写器。 */
    private final DatasetFiles files = new DatasetFiles(converter);

    /** 源版本与派生版本。 */
    private static final List<String> VERSIONS = List.of("v1", "v2");

    /**
     * 对停写的合成数据执行一次备份与异库恢复，清理临时桶成功后才输出报告。
     *
     * @throws Exception 任一存储、核对或清理步骤失败。
     */
    @Test
    void restoreQuiescentPoint() throws Exception {
        var databases = new RecoveryDatabases();
        databases.checkCluster();
        var endpoint = System.getenv("HUB_S3_ENDPOINT");
        assertTrue(endpoint.matches("https?://(127\\.0\\.0\\.1|localhost)(:\\d+)?/?"));
        var archive = Files.createDirectory(temp.resolve("archive"));
        var report = new LinkedHashMap<String, Object>();
        var hashes = new LinkedHashMap<String, String>();
        try (var client = MinioClient.builder()
                .endpoint(endpoint)
                .credentials(System.getenv("HUB_S3_ACCESS_KEY"), System.getenv("HUB_S3_SECRET_KEY"))
                .build()) {
            try (var source = new RecoveryBucket(client)) {
                backup(databases, source, archive, report);
            }
            try (var paths = Files.list(archive)) {
                for (var path : paths.toList()) {
                    hashes.put(path.getFileName().toString(), hash(path));
                }
            }
            assertEquals(9, hashes.size());
            // 源桶和源分析表已销毁。计时包含校验、建库、建桶、导入和全链路核对。
            var start = System.nanoTime();
            verifyHashes(archive, hashes);
            try (var target = new RecoveryBucket(client)) {
                target.enableVersioning();
                restore(databases, target, archive, report, start);
            }
            Files.writeString(archive.resolve("details.native"), "broken");
            assertThrows(AssertionError.class, () -> verifyHashes(archive, hashes));
        }
        report.put("archiveSha256", hashes);
        report.put("rejected", List.of("foreignProject", "wrongSample", "staleReceipt", "wrongUsage", "damagedArchive"));
        report.put("scope", "isolated-synthetic-storage-only");
        json.writerWithDefaultPrettyPrinter().writeValue(Path.of(System.getenv("HUB_DR_REPORT")).toFile(), report);
    }

    /**
     * 构造停写点，根据源库记录的精确分片版本导出备份。
     *
     * @param databases 临时服务库管理器。
     * @param source 临时源桶。
     * @param archive 归档目录。
     * @param report 演练记录。
     * @throws Exception 写入或备份失败。
     */
    private void backup(RecoveryDatabases databases, RecoveryBucket source, Path archive, Map<String, Object> report)
            throws Exception {
        var pins = json.createObjectNode();
        source.enableVersioning();
        var db = databases.create("control", null);
        RecoveryFixture.seed(db, databases.create("pipeline", null), databases.create("evaluation", null));
        for (var version : VERSIONS) {
            seedVersion(db, source, version, pins);
            var row = RecoveryFixture.snapshot(db, version);
            pins.putObject(version + ".parquet")
                    .put("key", row.get("object_key").toString())
                    .put("id", row.get("object_version_id").toString())
                    .put("bucket", source.store.bucket());
        }
        report.put("pointUtc", Instant.now().toString());
        // 刻意使当前对象与冻结版本不同，防止未带 versionId 的下载误通过。
        var shard = pins.required("v2.parquet");
        assertNotEquals(shard.required("id").asText(), source.put(
                shard.required("key").asText(), temp.resolve("v1.parquet")));
        databases.backup(archive);
        for (var name : List.of("v1.parquet", "v2.parquet", "v1.json", "v2.json")) {
            var pin = pins.required(name);
            source.store.download(pin.required("key").asText(), pin.required("id").asText(),
                    archive.resolve(name), 1024 * 1024);
            assertEquals(hash(temp.resolve(name)), hash(archive.resolve(name)));
        }
        json.writeValue(archive.resolve("pins.json").toFile(), pins);
        var input = json.createObjectNode();
        input.put("project_id", "dr").put("eval_task_id", "eval").put("sample_id", "s1")
                .put("dataset_version_id", "v2").put("split", "EVAL")
                .put("sample_hash", RecoveryFixture.snapshot(db, "v2").get("fingerprint").toString());
        var seed = temp.resolve("detail.json");
        json.writeValue(seed.toFile(), input);
        analytics("export", seed, archive.resolve("details.native"));
    }

    /**
     * 还原并核对三类存储，完成正向核对后才注入故障。
     *
     * @param databases 临时服务库管理器。
     * @param target 临时目标桶。
     * @param archive 已校验的备份目录。
     * @param report 演练记录。
     * @param start 开始校验归档的单调时钟读数。
     * @throws Exception 恢复、核对或故障断言失败。
     */
    private void restore(RecoveryDatabases databases, RecoveryBucket target, Path archive,
            Map<String, Object> report, long start) throws Exception {
        var control = databases.create("control", archive);
        var pipeline = databases.create("pipeline", archive);
        var evaluation = databases.create("evaluation", archive);
        RecoveryFixture.verify(control, pipeline, evaluation);
        var index = json.readTree(archive.resolve("pins.json").toFile());
        var mapping = json.createArrayNode();
        for (var version : VERSIONS) {
            restoreVersion(control, target, archive, version, index, mapping);
        }
        report.put("objects", mapping);
        var result = temp.resolve("result.json");
        analytics("restore", archive.resolve("details.native"), result);
        var detail = json.readTree(result.toFile());
        var fingerprint = RecoveryFixture.snapshot(control, "v2").get("fingerprint").toString();
        verifyDetail(detail, fingerprint);
        report.put("detail", detail);
        report.put("restoreAndCheckMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        report.put("databases", RecoveryDatabases.MODULES.keySet());
        report.put("verifiedVersions", VERSIONS);
        report.put("auditId", "audit");

        // 在读取完成后注入故障，确保损坏的包及错误的租户、修订、账目均无法验收。
        ObjectNode bad = detail.deepCopy();
        assertThrows(AssertionError.class, () -> verifyDetail(bad.put("project_id", "other"), fingerprint));
        assertThrows(AssertionError.class, () -> verifyDetail(detail, "0".repeat(64)));
        evaluation.update("UPDATE inference_sample_checkpoints SET published_revision=1");
        assertThrows(EmptyResultDataAccessException.class,
                () -> RecoveryFixture.verify(control, pipeline, evaluation));
        control.update("UPDATE project_monthly_usage SET tokens_used=13");
        evaluation.update("UPDATE inference_sample_checkpoints SET published_revision=2");
        assertThrows(EmptyResultDataAccessException.class,
                () -> RecoveryFixture.verify(control, pipeline, evaluation));
    }

    /**
     * 写入一条真实 Parquet 记录及独立清单，保留二者的原始版本号。
     *
     * @param db 源控制面。
     * @param source 独立源桶。
     * @param version 数据版本。
     * @param pins 各文件与精确对象版本的对应关系。
     * @throws Exception 对象或目录创建失败。
     */
    private void seedVersion(JdbcTemplate db, RecoveryBucket source, String version,
            ObjectNode pins) throws Exception {
        var sample = new DatasetSampleVO("s1", Modality.TEXT, DataSplit.EVAL, Map.of("text", "sample-" + version), List.of());
        var parquet = temp.resolve(version + ".parquet");
        try (var writer = files.writer(parquet)) {
            writer.write(files.record(sample));
        }
        var prefix = source.store.prefix("dr", "data", version);
        var key = prefix + "0.parquet";
        var shard = new DatasetShard(0, key, source.put(key, parquet), 1, Files.size(parquet));
        var manifest = temp.resolve(version + ".json");
        json.writeValue(manifest.toFile(), Map.of("projectId", "dr", "datasetId", "data", "versionId", version,
                "inputHash", hash(parquet), "shards", List.of(shard)));
        var manifestKey = prefix + "manifest.json";
        pins.putObject(version + ".json").put("key", manifestKey).put("id", source.put(manifestKey, manifest))
                .put("bucket", source.store.bucket());
        var fingerprint = converter.fingerprint(sample);
        RecoveryFixture.publish(db, version, shard, fingerprint,
                TaskRules.digest("2:s1:EVAL:" + fingerprint + "\n"), source.store.uri(manifestKey));
    }

    /**
     * 新桶生成新版本号。仅在演练映射中记录新旧对应关系，不改写冻结目录和清单。
     *
     * @param db 恢复后的控制面。
     * @param target 目标私有桶。
     * @param archive 归档路径。
     * @param version 需要核对的版本。
     * @param index 原始版本索引。
     * @param mapping 实际回读所用的新旧版本对照。
     * @throws Exception 对象内容、项目归属或版本不一致。
     */
    private void restoreVersion(JdbcTemplate db, RecoveryBucket target, Path archive, String version,
            JsonNode index, ArrayNode mapping) throws Exception {
        var row = RecoveryFixture.snapshot(db, version);
        for (var suffix : List.of(".json", ".parquet")) {
            var name = version + suffix;
            var pin = index.required(name);
            var key = pin.required("key").asText();
            var id = target.put(key, archive.resolve(name));
            assertFalse(id.isBlank());
            var copy = temp.resolve("read-" + name);
            target.store.download(key, id, copy, 1024 * 1024);
            assertEquals(hash(archive.resolve(name)), hash(copy));
            var item = mapping.addObject();
            item.set("source", pin);
            item.put("bucket", target.store.bucket()).put("id", id);
        }
        var manifest = json.readTree(temp.resolve("read-" + version + ".json").toFile());
        var pin = index.required(version + ".json");
        assertEquals("s3://" + pin.required("bucket").asText() + "/" + pin.required("key").asText(), row.get("storage_uri"));
        assertEquals("dr", manifest.required("projectId").asText());
        assertEquals("data", manifest.required("datasetId").asText());
        assertEquals(version, manifest.required("versionId").asText());
        assertEquals(1, manifest.required("shards").size());
        var shard = json.treeToValue(manifest.required("shards").required(0), DatasetShard.class);
        assertEquals(0, shard.getIndex());
        assertEquals(1, shard.getSampleCount());
        var original = index.required(version + ".parquet");
        assertEquals(pin.required("bucket"), original.required("bucket"));
        assertEquals(original.required("key").asText(), shard.getObjectKey());
        assertEquals(original.required("id").asText(), shard.getObjectVersionId());
        assertEquals(row.get("object_key"), shard.getObjectKey());
        assertEquals(row.get("object_version_id"), shard.getObjectVersionId());
        var file = temp.resolve("read-" + version + ".parquet");
        assertEquals(row.get("storage_bytes"), Files.size(file));
        assertEquals(shard.getStorageBytes(), Files.size(file));
        var samples = files.preview(file, List.of(0, 1));
        assertEquals(1, samples.size());
        var sample = samples.getFirst();
        assertEquals("s1", sample.getId());
        assertEquals(DataSplit.EVAL, sample.getSplit());
        var fingerprint = converter.fingerprint(sample);
        assertEquals(row.get("fingerprint"), fingerprint);
        assertEquals(row.get("digest"), TaskRules.digest("2:s1:EVAL:" + fingerprint + "\n"));
    }

    /**
     * 每次调用均创建独立分析目录，不访问运行中的 ClickHouse 服务。
     *
     * @param mode 导出或恢复。
     * @param input 合成样本或备份文件。
     * @param output 备份或恢复核对结果。
     * @throws Exception 进程超时或失败。
     */
    private void analytics(String mode, Path input, Path output) throws Exception {
        var process = new ProcessBuilder("wsl.exe", "--exec", "python3", "../scripts/database/recovery-clickhouse.py",
                System.getenv("HUB_DR_CLICKHOUSE"), mode)
                .redirectInput(input.toFile())
                .redirectOutput(output.toFile())
                .redirectError(temp.resolve(mode + ".log").toFile())
                .start();
        if (!process.waitFor(90, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
            throw new IllegalStateException("分析库演练超时");
        }
        assertEquals(0, process.exitValue(), "ClickHouse " + mode);
        assertTrue(Files.size(output) > 0);
    }

    /**
     * 验证最终修订与控制面样本、评测断点及结算一致。
     *
     * @param detail 恢复后唯一一行 FINAL 结果。
     * @param fingerprint 控制面目录指纹。
     */
    private void verifyDetail(JsonNode detail, String fingerprint) {
        assertEquals("dr", detail.required("project_id").asText());
        assertEquals("eval", detail.required("eval_task_id").asText());
        assertEquals("s1", detail.required("sample_id").asText());
        assertEquals(fingerprint, detail.required("sample_hash").asText());
        assertEquals("v2", detail.required("dataset_version_id").asText());
        assertEquals("EVAL", detail.required("split").asText());
        assertEquals(2, detail.required("revision").intValue());
        assertEquals(12, detail.required("tokens").longValue());
        assertEquals(12, detail.required("billed").longValue());
    }

    /**
     * 在恢复前逐一检查备份文件。
     *
     * @param directory 归档目录。
     * @param expected 备份时独立记录的摘要。
     * @throws Exception 缺少文件或读取失败。
     */
    private void verifyHashes(Path directory, Map<String, String> expected) throws Exception {
        for (var entry : expected.entrySet()) {
            assertEquals(entry.getValue(), hash(directory.resolve(entry.getKey())), entry.getKey());
        }
    }

    /**
     * 为本轮小型合成文件计算 SHA-256。
     *
     * @param path 本地文件。
     * @return 十六进制摘要。
     * @throws Exception 读取或摘要计算失败。
     */
    private String hash(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }
}
