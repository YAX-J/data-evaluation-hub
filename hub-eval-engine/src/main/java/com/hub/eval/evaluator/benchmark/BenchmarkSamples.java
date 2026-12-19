package com.hub.eval.evaluator.benchmark;

import com.google.re2j.Pattern;
import com.hub.core.bo.eval.TaskTemplateSnapshot;
import com.hub.core.enums.AnswerExtractor;
import com.hub.eval.sut.LimitedJsonPath;
import com.hub.core.enums.DataSplit;
import com.hub.core.model.DataSample;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 归一化发布版本中的标准 Benchmark 样本，并独立构造无答案的推理输入。 */
@Component
public class BenchmarkSamples {

    /** 标准发布数据支持的模板名称。 */
    private static final Set<String> FORMATS = Set.of("native", "mmlu", "ceval", "gsm8k", "humaneval", "retrieval");

    /** 评测私有字段不能附带到被测对象的请求。 */
    private static final Set<String> PRIVATE_FIELDS = Set.of(
            "reference", "label", "answer", "canonical_solution", "test", "tests", "entry_point",
            "sqliteSetup", "referenceSql", "expectedRows", "schema", "gold", "ground_truth",
            "expected_tools", "expectedTools");

    /**
     * 校验套件创建时提交的模板标识。
     *
     * @param name 模板名。
     * @return 固定规范名。
     */
    public String require(String name) {
        String normalized = name.toLowerCase(Locale.ROOT).replace("-", "");
        if (!FORMATS.contains(normalized)) {
            throw new IllegalArgumentException("不支持的 Benchmark 模板");
        }
        return normalized;
    }

    /**
     * 统一评判器读取的 prompt、reference 和测试字段。
     *
     * @param source 发布版本样本。
     * @param format 已登记模板。
     * @return 只用于评判的数据。
     */
    public DataSample adapt(DataSample source, String format) {
        if (source.getSplit() != DataSplit.EVAL && source.getSplit() != DataSplit.GOLD) {
            throw new IllegalArgumentException("Benchmark 仅允许 EVAL 和 GOLD 分区");
        }
        var payload = new LinkedHashMap<>(source.getPayload());
        switch (require(format)) {
            case "retrieval" -> {
                required(payload, "prompt");
                if (!(payload.get("topK") instanceof Number depth) || depth.intValue() < 1
                        || depth.intValue() > 1000 || depth.doubleValue() != depth.intValue()) {
                    throw new IllegalArgumentException("检索深度必须为 1 至 1000 的整数");
                }
                payload.put("reference", relevance(payload.get("reference")));
            }
            case "mmlu" -> choices(payload, true);
            case "ceval" -> choices(payload, false);
            case "gsm8k" -> {
                payload.put("prompt", required(payload, "question") + "\n在最后一行使用 #### 数值 给出最终答案。");
                payload.put("reference", number(required(payload, "answer")));
            }
            case "humaneval" -> {
                payload.put("prompt", required(payload, "prompt"));
                payload.put("entry_point", required(payload, "entry_point"));
                payload.put("test", required(payload, "test"));
            }
            default -> {
                // 原生数据保持发布时的结构。
            }
        }
        return replace(source, payload);
    }

    /**
     * 为模型构建输入。检索题仅附带深度，其他标准 Benchmark 只发送格式化题面。
     *
     * @param sample 已归一化的评测样本。
     * @param format 套件模板。
     * @return 可安全发送给被测对象的样本。
     */
    public DataSample input(DataSample sample, String format) {
        String benchmark = require(format);
        if (benchmark.equals("retrieval")) {
            return replace(sample, Map.of("prompt", required(sample.getPayload(), "prompt"),
                    "topK", sample.getPayload().get("topK")));
        }
        if (!benchmark.equals("native")) {
            return replace(sample, Map.of("prompt", required(sample.getPayload(), "prompt")));
        }
        var payload = new LinkedHashMap<>(sample.getPayload());
        PRIVATE_FIELDS.forEach(payload::remove);
        return replace(sample, payload);
    }

    /**
     * 归一化 Benchmark 输出后再执行规则比较。
     *
     * @param value 被测对象返回值。
     * @param format 套件模板。
     * @return 可比较的标准结果。
     */
    public Object answer(Object value, String format) {
        String benchmark = require(format);
        if (benchmark.equals("retrieval")) {
            if (!(value instanceof List<?> ids)) {
                throw new IllegalArgumentException("检索输出必须为有序标识数组");
            }
            // 按文档首次出现排名，多个片段命中同一文档时只占一个位置。
            return ids.stream().map(this::documentId).distinct().toList();
        }
        if (!(value instanceof String text)) {
            return value;
        }
        return switch (benchmark) {
            case "mmlu", "ceval" -> {
                var matcher = java.util.regex.Pattern.compile("(?i)^\\s*(?:answer\\s*[:：]\\s*|答案[:：]\\s*)?([A-D])(?:[.。)）\\s]|$)")
                        .matcher(text);
                yield matcher.find() ? matcher.group(1).toUpperCase(Locale.ROOT) : text;
            }
            case "gsm8k" -> number(text);
            default -> value;
        };
    }

    /**
     * 检查分级标注，排除没有正例而无法计算召回率的题目。
     *
     * @param reference 文档标识到相关度的映射。
     * @return 规范化且没有别名冲突的标注。
     */
    private Map<String, Double> relevance(Object reference) {
        if (!(reference instanceof Map<?, ?> labels)) {
            throw new IllegalArgumentException("缺少检索相关性标注");
        }
        var grades = new LinkedHashMap<String, Double>();
        labels.forEach((key, value) -> {
            if (!(value instanceof Number grade) || !Double.isFinite(grade.doubleValue())
                    || grade.doubleValue() < 0 || grade.doubleValue() > 32
                    || grades.putIfAbsent(documentId(key), grade.doubleValue()) != null) {
                throw new IllegalArgumentException("相关性标注非法或文档重复");
            }
        });
        if (grades.values().stream().noneMatch(grade -> grade > 0)) {
            throw new IllegalArgumentException("检索题必须有相关文档");
        }
        return grades;
    }

    /**
     * 将响应中的整数与 JSON 标注中的字符串键统一为同一标识。
     *
     * @param value 原始文档标识。
     * @return 规范化标识。
     */
    private String documentId(Object value) {
        if (value instanceof Integer || value instanceof Long) {
            return value.toString();
        }
        if (value instanceof String text && text.length() <= 256) {
            // 兼容规范化可能将不换行空格转换成普通空格，必须先规范化再判空和查重。
            String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).strip();
            if (!normalized.isEmpty()) {
                return normalized;
            }
        }
        throw new IllegalArgumentException("检索文档标识无效");
    }

    /**
     * 加载规范的四选一题目和金标。
     *
     * @param payload 当前行。
     * @param mmlu 是否采用 MMLU 列结构。
     */
    private void choices(Map<String, Object> payload, boolean mmlu) {
        List<?> possibilities = mmlu && payload.get("choices") instanceof List<?> values
                ? values : List.of(required(payload, "A"), required(payload, "B"),
                        required(payload, "C"), required(payload, "D"));
        if (possibilities.size() != 4 || possibilities.stream().anyMatch(value -> !(value instanceof String))) {
            throw new IllegalArgumentException("Benchmark 选择题必须有四个选项");
        }
        var prompt = new StringBuilder(required(payload, "question")).append('\n');
        for (int index = 0; index < 4; index++) {
            prompt.append((char) ('A' + index)).append(". ").append(possibilities.get(index)).append('\n');
        }
        Object raw = payload.get("answer");
        String reference = raw instanceof Number index && index.intValue() >= 0 && index.intValue() < 4
                ? String.valueOf((char) ('A' + index.intValue())) : required(payload, "answer").toUpperCase(Locale.ROOT);
        if (!reference.matches("[A-D]")) {
            throw new IllegalArgumentException("Benchmark 选择题金标无效");
        }
        payload.put("prompt", prompt.append("只输出选项字母。").toString());
        payload.put("reference", reference);
    }

    /**
     * 从标记后的内容提取最终数值，保留规范十进制。
     *
     * @param text 样本或模型文本。
     * @return 规范数值，无法提取时保留原文供比较。
     */
    private String number(String text) {
        int marker = text.lastIndexOf("####");
        String answer = marker >= 0 ? text.substring(marker + 4).strip() : text.strip();
        var matcher = java.util.regex.Pattern.compile("^[-+]?[0-9][0-9,]*(?:\\.[0-9]+)?").matcher(answer);
        if (matcher.find()) {
            return new BigDecimal(matcher.group().replace(",", "")).stripTrailingZeros().toPlainString();
        }
        return text;
    }

    /**
     * 读取 Benchmark 必填文本。
     *
     * @param row 样本字段。
     * @param key 字段名。
     * @return 字段值。
     */
    private String required(Map<String, Object> row, String key) {
        if (!(row.get(key) instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException("缺少 Benchmark 必填文本");
        }
        return text;
    }

    /**
     * 保留来源、标识和分区，仅投影运行时载荷。
     *
     * @param source 来源样本。
     * @param payload 新运行时载荷。
     * @return 独立的不可变快照。
     */
    private DataSample replace(DataSample source, Map<String, Object> payload) {
        return new DataSample(source.getSampleId(), source.getModality(), source.getSplit(),
                source.getSourceLineage(), source.getTags(), payload);
    }

    /** 只允许单层命名变量，替换结果不再参与解析。 */
    private static final Pattern SLOT = Pattern.compile("[{][{]([A-Za-z_][A-Za-z0-9_]{0,63})[}][}]");

    /**
     * 应用冻结模板，保留供本地评分使用的标注。
     *
     * @param sample 原始样本。
     * @param template 已发布快照。
     * @return 含提示的评分样本。
     */
    public DataSample render(DataSample sample, TaskTemplateSnapshot template) {
        if (template.getSource().startsWith("builtin/")) {
            return adapt(sample, template.getTemplateId());
        }
        var payload = new LinkedHashMap<>(adapt(sample, "native").getPayload());
        var prompt = new StringBuilder();
        String pattern = template.getPrompt();
        var matcher = SLOT.matcher(pattern);
        int start = 0;
        while (matcher.find()) {
            String key = matcher.group(1);
            Object value = payload.get(key);
            if (!template.getVariables().contains(key) || PRIVATE_FIELDS.contains(key)
                    || template.getPrivateFields().contains(key)
                    || !(value instanceof String || value instanceof Number || value instanceof Boolean)) {
                throw new IllegalArgumentException("模板变量不可用");
            }
            prompt.append(pattern, start, matcher.start()).append(value);
            if (prompt.length() > 65536) {
                throw new IllegalArgumentException("模板输入过长");
            }
            start = matcher.end();
        }
        prompt.append(pattern, start, pattern.length());
        if (prompt.isEmpty() || prompt.length() > 65536) {
            throw new IllegalArgumentException("模板输入长度无效");
        }
        payload.put("prompt", prompt.toString());
        return replace(sample, payload);
    }

    /**
     * 自定义模板只向适配器投影最终文本。
     *
     * @param sample 评分样本。
     * @param template 发布快照。
     * @return 推理输入。
     */
    public DataSample project(DataSample sample, TaskTemplateSnapshot template) {
        if (template.getSource().startsWith("builtin/")) {
            return input(sample, template.getTemplateId());
        }
        return replace(sample, Map.of("prompt", sample.getPayload().get("prompt")));
    }

    /**
     * 对模型输出执行受限提取，不执行脚本或表达式。
     *
     * @param output 模型输出。
     * @param template 发布快照。
     * @return 指标输入。
     */
    public Object extract(Map<String, Object> output, TaskTemplateSnapshot template) {
        var kind = template.getExtractor();
        Object value = output.getOrDefault("value", output.get("text"));
        if (kind == AnswerExtractor.JSON_PATH) {
            try {
                Object extracted = LimitedJsonPath.read(output, template.getExpression());
                if (extracted == null) {
                    throw new IllegalArgumentException("METRIC_EXTRACTION_FAILED");
                }
                return extracted;
            } catch (com.hub.core.exception.SutInvocationException missing) {
                throw new IllegalArgumentException("METRIC_EXTRACTION_FAILED");
            }
        }
        if (kind == AnswerExtractor.LIST_ID) {
            return answer(value, "retrieval");
        }
        if (kind == AnswerExtractor.PASSTHROUGH) {
            return value;
        }
        String expression = kind == AnswerExtractor.CODE_FENCE
                ? "(?s)```[^\\n]*\\n(.*?)```" : template.getExpression();
        if (expression == null || expression.isBlank() || expression.length() > 512) {
            throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
        }
        if (!(value instanceof String text) || text.length() > 32768) {
            throw new IllegalArgumentException("METRIC_INPUT_TOO_LONG");
        }
        Pattern compiled;
        try {
            compiled = Pattern.compile(expression);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
        }
        var match = compiled.matcher(text);
        if (!match.find()) {
            throw new IllegalArgumentException("METRIC_EXTRACTION_FAILED");
        }
        String extracted = match.group(match.groupCount() > 0 ? 1 : 0);
        if (extracted == null) {
            throw new IllegalArgumentException("METRIC_EXTRACTION_FAILED");
        }
        return extracted;
    }
}
