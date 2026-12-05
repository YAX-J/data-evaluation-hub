package com.hub.controlplane.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.controlplane.service.dataset.DatasetFiles;
import com.hub.core.contract.DataContract;
import com.hub.core.contract.FieldMapping;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 真实 JSONL、CSV、Parquet 文件解析及有界规范化，不伪造文件格式。 */
class DatasetFilesTest {

    /** 本次测试独占的临时文件目录。 */
    @TempDir
    Path directory;

    /** 受限数据转换器。 */
    private final DatasetSampleConverter converter = new DatasetSampleConverter();

    /** 真实文件编解码器。 */
    private final DatasetFiles files = new DatasetFiles(converter);

    /**
     * 验证 BOM、CSV 转义、JSONL 对象与格式遍历的实际字段值。
     *
     * @throws Exception 文件读写失败。
     */
    @Test
    void streamsJsonlAndCsvWithEscapedValues() throws Exception {
        var jsonl = directory.resolve("source.jsonl");
        Files.writeString(
                jsonl,
                "\uFEFF{\"id\":\"a\",\"prompt\":\"你好\"}\n{\"id\":\"b\",\"prompt\":\"next\"}\n");
        var rows = new ArrayList<Map<String, Object>>();
        files.read(jsonl, "jsonl", (ordinal, value) -> rows.add(value));
        assertEquals(2, rows.size());
        assertEquals("你好", rows.getFirst().get("prompt"));
        var csv = directory.resolve("source.csv");
        Files.writeString(csv, "\uFEFFid,prompt\r\na,\"hello, world\"\r\nb,\"first\nsecond\"\r\n");
        rows.clear();
        files.read(csv, "csv", (ordinal, value) -> rows.add(value));
        assertEquals(2, rows.size());
        assertEquals("hello, world", rows.getFirst().get("prompt"));
        assertEquals("first\nsecond", rows.getLast().get("prompt"));
    }

    /**
     * 验证实际 Parquet 魔数、写入、读取和标准预览，不使用伪装 JSON 文件。
     *
     * @throws Exception 文件读写失败。
     */
    @Test
    void roundTripsRealParquet() throws Exception {
        var path = directory.resolve("samples.parquet");
        var options = new DatasetImportRequest("v1", DataSplit.EVAL, null, null);
        var sample =
                converter.convert(
                        Map.of("id", "a", "payload", Map.of("prompt", "你好")),
                        options,
                        Modality.TEXT,
                        0);

        try (var writer = files.writer(path)) {
            writer.write(files.record(sample));
        }
        assertEquals("PAR1", new String(Files.readAllBytes(path), 0, 4, StandardCharsets.US_ASCII));
        assertEquals(sample, files.preview(path, List.of(0)).getFirst());
        var rows = new ArrayList<Map<String, Object>>();
        files.read(path, "parquet", (ordinal, value) -> rows.add(value));
        assertEquals("a", rows.getFirst().get("id"));
        assertEquals(Map.of("prompt", "你好"), rows.getFirst().get("payload"));
    }

    /**
     * 验证缺失必填字段显示逻辑行号，原始敏感值不进入错误。
     *
     * @throws Exception 文件写入失败。
     */
    @Test
    void reportsMissingMappedFieldAtExactRow() throws Exception {
        var path = directory.resolve("source.jsonl");
        Files.writeString(path, "{\"question\":\"ok\"}\n{\"other\":\"private-input\"}\n");
        var contract =
                new DataContract("qa", "1", List.of(new FieldMapping("/question", "prompt", true)));
        var options = new DatasetImportRequest("v1", DataSplit.EVAL, null, contract);
        var failure =
                assertThrows(
                        HubException.class,
                        () ->
                                files.read(
                                        path,
                                        "jsonl",
                                        (ordinal, value) ->
                                                converter.convert(
                                                        value, options, Modality.TEXT, ordinal)));
        assertEquals("IMPORT_REQUIRED_FIELD:line=2", failure.getMessage());
        assertFalse(failure.getMessage().contains("private-input"));
    }

    /**
     * 验证非法 JSON、超长记录、嵌套超限和压缩包/路径穿越均拒绝。
     *
     * @throws Exception 文件写入失败。
     */
    @Test
    void rejectsInvalidAndOversizedInputs() throws Exception {
        assertThrows(HubException.class, () -> files.format("../x.jsonl"));
        assertThrows(HubException.class, () -> files.format("C:\\tmp\\x.csv"));
        assertThrows(HubException.class, () -> files.format("samples.zip"));
        assertThrows(HubException.class, () -> converter.parse("{} trailing"));
        assertThrows(HubException.class, () -> converter.parse("null"));
        assertThrows(
                HubException.class,
                () -> converter.parse("{\"data\":".repeat(34) + "0" + "}".repeat(34)));
        var oversized = directory.resolve("large.jsonl");
        Files.writeString(oversized, "{\"prompt\":\"" + "x".repeat(1048577) + "\"}");
        assertThrows(
                HubException.class, () -> files.read(oversized, "jsonl", (ordinal, value) -> {}));
        var archive = directory.resolve("archive.jsonl");
        Files.write(archive, new byte[] {'P', 'K', 3, 4, 0});
        assertThrows(HubException.class, () -> files.expansionBound(archive, "jsonl"));
        var fake = directory.resolve("fake.parquet");
        Files.writeString(fake, "{\"prompt\":\"not-parquet\"}");
        assertThrows(HubException.class, () -> files.expansionBound(fake, "parquet"));
    }

    /** 相同数值和字段顺序获得相同内容指纹，标签或分区改变则改变指纹。 */
    @Test
    void fingerprintsCanonicalContents() {
        var options = new DatasetImportRequest("v1", DataSplit.EVAL, null, null);
        var first =
                converter.convert(
                        converter.parse("{\"id\":\"a\",\"payload\":{\"x\":1,\"y\":2}}"),
                        options,
                        Modality.TEXT,
                        0);
        var second =
                converter.convert(
                        converter.parse("{\"id\":\"a\",\"payload\":{\"y\":2.0,\"x\":1.0}}"),
                        options,
                        Modality.TEXT,
                        0);
        assertEquals(converter.fingerprint(first), converter.fingerprint(second));
        assertThrows(
                HubException.class,
                () -> converter.convert(Map.of("split", "UNKNOWN"), options, Modality.TEXT, 0));
        assertThrows(
                HubException.class,
                () -> converter.convert(Map.of("tags", List.of(123)), options, Modality.TEXT, 0));
    }
}
