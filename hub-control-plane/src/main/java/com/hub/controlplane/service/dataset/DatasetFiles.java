package com.hub.controlplane.service.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.controlplane.converter.dataset.DatasetSampleConverter;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.vo.dataset.DatasetSampleVO;
import java.io.BufferedReader;
import java.io.FilterReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.io.RandomAccessFile;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import lombok.RequiredArgsConstructor;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.apache.commons.csv.CSVFormat;
import org.apache.parquet.avro.AvroParquetReader;
import org.apache.parquet.avro.AvroParquetWriter;
import org.apache.parquet.conf.PlainParquetConfiguration;
import org.apache.parquet.hadoop.ParquetFileReader;
import org.apache.parquet.hadoop.ParquetFileWriter;
import org.apache.parquet.hadoop.ParquetWriter;
import org.apache.parquet.hadoop.metadata.CompressionCodecName;
import org.apache.parquet.io.LocalInputFile;
import org.apache.parquet.io.LocalOutputFile;
import org.springframework.stereotype.Service;

/** 有界文件解析与真实 Parquet 编码，既不整批读取样本，也不展开压缩包。 */
@Service
@RequiredArgsConstructor
public class DatasetFiles {

    /** 服务内独立的数据转换器。 */
    private final DatasetSampleConverter converter;

    /** 分片内统一结构，原始字段以有界 JSON 保存，支持多模态资源引用。 */
    private static final Schema SAMPLE_SCHEMA =
            new Schema.Parser()
                    .parse(
                            """
                                {\"type\":\"record\",\"name\":\"hub_sample\",\"fields\":[
                                    {\"name\":\"id\",\"type\":\"string\"},{\"name\":\"modality\",\"type\":\"string\"},
                                    {\"name\":\"split\",\"type\":\"string\"},{\"name\":\"payload\",\"type\":\"string\"},
                                    {\"name\":\"tags\",\"type\":\"string\"}]}
                                \
                                """);

    /**
     * 校验文件名和扩展名，不将用户文件名拼接到本机或对象路径。
     *
     * @param filename 上传原始名称。
     * @return jsonl、csv 或 parquet。
     */
    public String format(String filename) {
        if (filename == null
                || filename.contains("/")
                || filename.contains("\\")
                || filename.contains("..")
                || filename.indexOf(0) >= 0) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "文件名不合法或包含路径");
        }

        var index = filename.lastIndexOf('.');
        var extension = index < 0 ? "" : filename.substring(index + 1).toLowerCase(Locale.ROOT);

        if (!List.of("jsonl", "csv", "parquet").contains(extension)) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "仅支持 JSONL、CSV、Parquet，压缩包不接受导入");
        }

        return extension;
    }

    /**
     * 在上传前验证容器边界，并给出保守的规范化存储预算。
     *
     * @param path 实际输入文件。
     * @param format 已识别格式。
     * @return 不超过五百一十二 MiB 的展开预算。
     */
    public long expansionBound(Path path, String format) {
        try (var input = Files.newInputStream(path)) {
            var magic = input.readNBytes(4);

            if (magic.length >= 2
                    && ((magic[0] == 'P' && magic[1] == 'K')
                            || (magic[0] == 0x1f && magic[1] == (byte) 0x8b))) {
                throw new IOException("Archive not accepted");
            }
            if (!format.equals("parquet")) {
                return Math.min(512L * 1024 * 1024, Math.max(1024 * 1024, Files.size(path) * 32));
            }

            try (var file = new RandomAccessFile(path.toFile(), "r")) {
                if (file.length() < 12 || !Arrays.equals(magic, new byte[] {'P', 'A', 'R', '1'})) {
                    throw new IOException("Parquet signature invalid");
                }
                file.seek(file.length() - 8);
                int footerSize = Integer.reverseBytes(file.readInt());
                byte[] end = new byte[4];
                file.readFully(end);

                if (footerSize < 0
                        || footerSize > 1048576
                        || footerSize > file.length() - 12
                        || !Arrays.equals(end, magic)) {
                    throw new IOException("Parquet footer limit");
                }
            }
            long bytes = 0;
            long rows = 0;

            try (var footer = ParquetFileReader.open(new LocalInputFile(path))) {
                for (var block : footer.getFooter().getBlocks()) {
                    bytes = Math.addExact(bytes, block.getTotalByteSize());
                    rows = Math.addExact(rows, block.getRowCount());

                    if (block.getTotalByteSize() > 64 * 1024 * 1024
                            || bytes > 512L * 1024 * 1024
                            || rows > 1000000) {
                        throw new IOException("Parquet expansion limit");
                    }
                }
            }

            return Math.min(512L * 1024 * 1024, Math.max(1024 * 1024, bytes * 4 + rows * 128));
        } catch (Exception exception) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "文件签名或展开边界不合法，不接受压缩包");
        }
    }

    /**
     * 根据实际输入逐条读取，并将安全错误绑定到逻辑行号。
     *
     * @param path 服务创建的临时文件。
     * @param format 已验证的格式。
     * @param consumer 接收从零开始的行序号与字段对象。
     */
    public void read(
            Path path,
            String format,
            BiConsumer<Long, Map<String, Object>> consumer) {
        long[] row = {0};
        BiConsumer<Long, Map<String, Object>> bounded =
                (ordinal, value) -> {
                    row[0] = ordinal;

                    if (ordinal >= 1000000) {
                        throw new HubException(ErrorCode.INVALID_PAYLOAD, "IMPORT_ROW_LIMIT");
                    }
                    consumer.accept(ordinal, value);
                };

        try {
            if (format.equals("parquet")) {
                readParquet(path, bounded);
            } else {
                try (var reader = textReader(path, format.equals("csv"))) {
                    if (format.equals("csv")) {
                        var csv =
                                CSVFormat.RFC4180
                                        .builder()
                                        .setHeader()
                                        .setSkipHeaderRecord(true)
                                        .setAllowMissingColumnNames(false)
                                        .get();

                        try (var parser = csv.parse(reader)) {
                            if (parser.getHeaderNames().isEmpty()
                                    || new HashSet<>(parser.getHeaderNames()).size()
                                            != parser.getHeaderNames().size()) {
                                throw new IOException("CSV header is invalid");
                            }

                            long ordinal = 0;
                            var records = parser.iterator();
                            while (true) {
                                row[0] = ordinal;

                                if (!records.hasNext()) {
                                    break;
                                }

                                var record = records.next();

                                if (!record.isConsistent()) {
                                    throw new IOException("CSV width differs");
                                }
                                bounded.accept(ordinal++, new LinkedHashMap<>(record.toMap()));
                            }
                        }
                    } else {
                        var buffered = new BufferedReader(reader);
                        String line;
                        long ordinal = 0;
                        while (true) {
                            row[0] = ordinal;
                            line = buffered.readLine();

                            if (line == null) {
                                break;
                            }
                            if (ordinal == 0 && line.startsWith("\uFEFF")) {
                                line = line.substring(1);
                            }
                            bounded.accept(ordinal++, converter.parse(line));
                        }
                    }
                }
            }
        } catch (HubException exception) {
            var code = exception.getMessage();

            if (code.matches("IMPORT_[A-Z_]+(:line=[0-9]+)?")) {
                throw new HubException(
                        exception.getErrorCode(),
                        code.contains(":line=") ? code : code + ":line=" + (row[0] + 1));
            }
            // 租约或持久化失败必须原样传播领域码，不能变成输入错误后继续执行。
            throw exception;
        } catch (Exception exception) {
            throw new HubException(
                    ErrorCode.INVALID_PAYLOAD,
                    "IMPORT_INVALID_" + format.toUpperCase(Locale.ROOT) + ":line=" + (row[0] + 1));
        }
    }

    /**
     * 创建固定内存上界的真实 Parquet 写入器。
     *
     * @param path 临时输出路径。
     * @return 必须关闭的流式写入器。
     * @throws IOException 创建失败。
     */
    public ParquetWriter<GenericRecord> writer(Path path) throws IOException {
        return AvroParquetWriter.<GenericRecord>builder(new LocalOutputFile(path))
                .withConf(new PlainParquetConfiguration())
                .withSchema(SAMPLE_SCHEMA)
                .withDataModel(GenericData.get())
                .withWriteMode(ParquetFileWriter.Mode.OVERWRITE)
                .withCompressionCodec(CompressionCodecName.UNCOMPRESSED)
                .withRowGroupSize(8 * 1024 * 1024)
                .withPageSize(65536)
                .withDictionaryEncoding(false)
                .build();
    }

    /**
     * 编码标准样本为固定结构的 Parquet 行。
     *
     * @param sample 标准样本。
     * @return 实际 Avro 记录。
     */
    public GenericRecord record(DatasetSampleVO sample) {
        var record = new GenericData.Record(SAMPLE_SCHEMA);
        record.put("id", sample.getId());
        record.put("modality", sample.getModality().name());
        record.put("split", sample.getSplit().name());
        record.put("payload", converter.encode(sample.getPayload()));
        record.put("tags", converter.encode(sample.getTags()));

        return record;
    }

    /**
     * 从一个有界规范分片中读取指定行，最多读取该分片的一千条数据。
     *
     * @param path 真实 Parquet 文件。
     * @param positions 当前页需要的位置。
     * @return 预览样本。
     */
    public List<DatasetSampleVO> preview(Path path, List<Integer> positions) {
        var values = new ArrayList<DatasetSampleVO>();

        try (var reader =
                AvroParquetReader.<GenericRecord>builder(
                                new LocalInputFile(path), new PlainParquetConfiguration())
                        .withDataModel(GenericData.get())
                        .build()) {
            GenericRecord record;
            int position = 0;
            while ((record = reader.read()) != null) {
                if (positions.contains(position)) {
                    var raw = new LinkedHashMap<String, Object>();
                    raw.put("id", record.get("id").toString());
                    raw.put("split", record.get("split").toString());
                    raw.put("payload", converter.parse(record.get("payload").toString()));
                    raw.put(
                            "tags",
                            new ObjectMapper()
                                    .readValue(record.get("tags").toString(), List.class));
                    values.add(
                            converter.convertStored(
                                    raw,
                                    new DatasetImportRequest("preview", DataSplit.EVAL, null, null),
                                    Modality.valueOf(record.get("modality").toString()),
                                    position));
                }
                position++;
            }

            return values;
        } catch (Exception exception) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "数据分片无法读取");
        }
    }

    /**
     * 检查 Parquet 展开体积和页组上界后读取真实记录，使用 GenericData 阻止具体类恢复。
     *
     * @param path 有界输入。
     * @param consumer 逐条接收器。
     * @throws IOException 解析或边界校验失败。
     */
    private void readParquet(Path path, BiConsumer<Long, Map<String, Object>> consumer)
            throws IOException {
        expansionBound(path, "parquet");

        try (var footer = ParquetFileReader.open(new LocalInputFile(path))) {
            long total = 0;
            for (var block : footer.getFooter().getBlocks()) {
                total = Math.addExact(total, block.getTotalByteSize());

                if (block.getTotalByteSize() > 64 * 1024 * 1024 || total > 512L * 1024 * 1024) {
                    throw new IOException("Parquet expansion limit");
                }
            }
        }

        try (var reader =
                AvroParquetReader.<GenericRecord>builder(
                                new LocalInputFile(path), new PlainParquetConfiguration())
                        .withDataModel(GenericData.get())
                        .build()) {
            GenericRecord record;
            long ordinal = 0;
            while ((record = reader.read()) != null) {
                @SuppressWarnings("unchecked")
                var value = (Map<String, Object>) avro(record, 0);

                if (record.getSchema().getName().equals("hub_sample")) {
                    value.put("payload", converter.parse(String.valueOf(value.get("payload"))));

                    try {
                        value.put(
                                "tags",
                                new ObjectMapper()
                                        .readValue(String.valueOf(value.get("tags")), List.class));
                    } catch (Exception exception) {
                        throw new IOException("Canonical tags invalid");
                    }
                }
                consumer.accept(ordinal++, value);
            }
        }
    }

    /**
     * 只恢复标准数据类型，不实例化用户提交的类名。
     *
     * @param value Avro 值。
     * @param depth 当前深度。
     * @return 普通 JSON 载荷。
     */
    private Object avro(Object value, int depth) {
        if (depth > 32) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "IMPORT_NESTING_LIMIT");
        }
        if (value instanceof GenericRecord record) {
            var result = new LinkedHashMap<String, Object>();
            record.getSchema()
                    .getFields()
                    .forEach(
                            field ->
                                    result.put(
                                            field.name(),
                                            avro(record.get(field.name()), depth + 1)));

            return result;
        }
        if (value instanceof Map<?, ?> map) {
            var result = new LinkedHashMap<String, Object>();
            map.forEach((key, child) -> result.put(key.toString(), avro(child, depth + 1)));

            return result;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(child -> avro(child, depth + 1)).toList();
        }
        if (value instanceof CharSequence text) {
            return text.toString();
        }
        if (value instanceof ByteBuffer binary) {
            var copy = binary.asReadOnlyBuffer();
            var bytes = new byte[copy.remaining()];
            copy.get(bytes);

            return Base64.getEncoder().encodeToString(bytes);
        }

        return value;
    }

    /**
     * 严格 UTF-8 解码并限制一个逻辑记录的字符数。
     *
     * @param path 有界文件。
     * @param csv 是否按 CSV 引号识别记录边界。
     * @return 有界读取器。
     * @throws IOException 文件无法打开。
     */
    private Reader textReader(Path path, boolean csv) throws IOException {
        var reader =
                new PushbackReader(
                        new InputStreamReader(
                                Files.newInputStream(path),
                                StandardCharsets.UTF_8
                                        .newDecoder()
                                        .onMalformedInput(CodingErrorAction.REPORT)
                                        .onUnmappableCharacter(CodingErrorAction.REPORT)),
                        1);
        int first = reader.read();

        if (first >= 0 && first != '\uFEFF') {
            reader.unread(first);
        }

        return new RecordReader(reader, csv);
    }

    /** 在解析器分配超大字符串前限制记录大小，CSV 引号内换行不会重置计数。 */
    private static final class RecordReader extends FilterReader {

        /** 是否按 CSV 引号跟踪记录。 */
        private final boolean csv;

        /** 当前记录字符数。 */
        private int count;

        /** CSV 当前是否位于引号内。 */
        private boolean quoted;

        /**
         * 建立当前文件专用的记录边界。
         *
         * @param source 原始字符流。
         * @param csv 是否使用 CSV 记录语义。
         */
        private RecordReader(Reader source, boolean csv) {
            super(source);
            this.csv = csv;
        }

        /**
         * 逐批检查记录长度。
         *
         * @param buffer 目标缓冲。
         * @param offset 起点。
         * @param length 最多读取量。
         * @return 实际字符数。
         * @throws IOException 记录过大或解码失败。
         */
        @Override
        public int read(
                char[] buffer,
                int offset,
                int length) throws IOException {
            int read = super.read(buffer, offset, length);
            for (int index = offset; index < offset + read; index++) {
                inspect(buffer[index]);
            }

            return read;
        }

        /**
         * 单字符读取也应用相同边界。
         *
         * @return 当前字符或流结束。
         * @throws IOException 记录过大。
         */
        @Override
        public int read() throws IOException {
            int value = super.read();

            if (value >= 0) {
                inspect((char) value);
            }

            return value;
        }

        /**
         * 记录长度上界独立于解析器内部字符串扩容。
         *
         * @param character 当前字符。
         * @throws IOException 超过一 MiB 字符时拒绝。
         */
        private void inspect(char character) throws IOException {
            count++;

            if (count > 1048576) {
                throw new IOException("Record size limit");
            }
            if (csv && character == '"') {
                quoted = !quoted;
            }
            if (character == '\n' && (!csv || !quoted)) {
                count = 0;
            }
        }
    }
}
