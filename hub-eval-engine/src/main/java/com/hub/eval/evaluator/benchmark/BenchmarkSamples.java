package com.hub.eval.evaluator.benchmark;

import com.hub.core.enums.DataSplit;
import com.hub.core.model.DataSample;
import java.math.BigDecimal;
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
    private static final Set<String> FORMATS = Set.of("native", "mmlu", "ceval", "gsm8k", "humaneval");

    /** 评测私有字段不能附带到被测对象的请求。 */
    private static final Set<String> PRIVATE_FIELDS = Set.of(
            "reference", "label", "answer", "canonical_solution", "test", "tests", "entry_point",
            "sqliteSetup", "referenceSql", "expectedRows", "schema", "gold", "ground_truth");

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
     * 为模型构建输入。标准 Benchmark 只发送格式化题面。
     *
     * @param sample 已归一化的评测样本。
     * @param format 套件模板。
     * @return 可安全发送给被测对象的样本。
     */
    public DataSample input(DataSample sample, String format) {
        if (!require(format).equals("native")) {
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
        if (!(value instanceof String text)) {
            return value;
        }
        return switch (require(format)) {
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
}
