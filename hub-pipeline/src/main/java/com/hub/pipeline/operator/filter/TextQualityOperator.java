package com.hub.pipeline.operator.filter;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.dto.pipeline.TextQualityConfig;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.PluginCapability;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.pipeline.operator.BuiltinOperator;
import com.hub.pipeline.operator.OperatorValues;
import java.io.Serial;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 按 Unicode 长度、异常字符、语种和字面词库过滤文本。 */
@Component
public class TextQualityOperator extends BuiltinOperator implements RowOperator {

    /** 序列化版本。 */
    @Serial
    private static final long serialVersionUID = 1L;

    /** {@inheritDoc} */
    @Override
    public String id() {
        return "hub.filter.text-quality";
    }

    /** {@inheritDoc} */
    @Override
    public PluginDescriptor descriptor() {
        return describe(
                "文本质量过滤",
                "按长度、异常字符比例、语种及词库筛选文本",
                PluginCapability.ROW,
                Map.of(
                        "textField",
                        field(),
                        "minLength",
                        integer(0, 262144),
                        "maxLength",
                        integer(0, 262144),
                        "maxNoisePercent",
                        integer(0, 100),
                        "language",
                        choice("ANY", "ZH", "EN", "JA", "KO", "RU", "AR"),
                        "blockedTerms",
                        Map.of(
                                "type",
                                "array",
                                "maxItems",
                                64,
                                "items",
                                Map.of("type", "string", "minLength", 1, "maxLength", 128))));
    }

    /** {@inheritDoc} */
    @Override
    public List<DataSample> apply(DataSample sample, PipelineContext context) {
        var config = OperatorValues.config(context, TextQualityConfig.class);
        int minimum = config.getMinLength();
        int maximum = config.getMaxLength();

        if (minimum > maximum) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_INVALID_LENGTH_RANGE");
        }

        String text = OperatorValues.text(sample, config.getTextField());
        int length = text.codePointCount(0, text.length());
        int limit = config.getMaxNoisePercent();
        String language = config.getLanguage();

        if (length < minimum
                || length > maximum
                || text.codePoints().filter(this::noise).count() * 100 > (long) length * limit
                || (!language.equals("ANY") && !language.equals(language(text)))) {
            return List.of();
        }

        var lower = text.toLowerCase(Locale.ROOT);

        if (config.getBlockedTerms().stream()
                .anyMatch(term -> lower.contains(term.toLowerCase(Locale.ROOT)))) {
            return List.of();
        }

        return List.of(sample);
    }

    /**
     * 判断替换字符、不可用码位及字符符号，保留常用空白和标点。
     *
     * @param value Unicode 码位。
     * @return 是否计入噪声。
     */
    private boolean noise(int value) {
        if (Character.isWhitespace(value)) {
            return false;
        }
        return value == 0xfffd
                || switch (Character.getType(value)) {
                    case Character.CONTROL,
                                    Character.FORMAT,
                                    Character.UNASSIGNED,
                                    Character.SURROGATE,
                                    Character.PRIVATE_USE,
                                    Character.MATH_SYMBOL,
                                    Character.MODIFIER_SYMBOL,
                                    Character.OTHER_SYMBOL ->
                            true;
                    default -> false;
                };
    }

    /**
     * 根据主导字系识别常见语种。英语要求拉丁字系且至少一个常见英语词。
     *
     * @param text 已有界文本。
     * @return 语种或无法判定的空字符串。
     */
    private String language(String text) {
        var counts = new EnumMap<Character.UnicodeScript, Long>(Character.UnicodeScript.class);
        text.codePoints()
                .filter(Character::isLetter)
                .forEach(value -> counts.merge(Character.UnicodeScript.of(value), 1L, Long::sum));
        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        long han = counts.getOrDefault(Character.UnicodeScript.HAN, 0L);
        long kana =
                counts.getOrDefault(Character.UnicodeScript.HIRAGANA, 0L)
                        + counts.getOrDefault(Character.UnicodeScript.KATAKANA, 0L);

        if (kana > 0 && (kana + han) * 2 > total) {
            return "JA";
        }
        for (var entry : counts.entrySet()) {
            if (entry.getValue() * 2 <= total) {
                continue;
            }
            return switch (entry.getKey()) {
                case HAN -> "ZH";
                case HANGUL -> "KO";
                case CYRILLIC -> "RU";
                case ARABIC -> "AR";
                case LATIN -> english(text) ? "EN" : "";
                default -> "";
            };
        }

        return "";
    }

    /**
     * 查找英语常见功能词，未知拉丁字系短文本不猜测。
     *
     * @param text 拉丁字系为主的文本。
     * @return 是否符合英语启发式。
     */
    private boolean english(String text) {
        var words =
                Set.of(
                        "the", "this", "that", "and", "with", "you", "is", "are", "for", "of", "in",
                        "a", "to", "we", "it", "hello");
        return Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^a-z]+"))
                .anyMatch(words::contains);
    }
}
