package com.hub.pipeline.operator.normalize;

import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.dto.pipeline.TextNormalizeConfig;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.PluginCapability;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.pipeline.operator.BuiltinOperator;
import com.hub.pipeline.operator.OperatorValues;
import com.ibm.icu.text.Transliterator;
import java.io.Serial;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 离线规整文本与标准多轮消息，保留未选择字段及源血缘。 */
@Component
public class TextNormalizeOperator extends BuiltinOperator implements RowOperator {

    /** 序列化版本。 */
    @Serial
    private static final long serialVersionUID = 1L;

    /** 优先去除脚本、样式和注释，再去除独立标签。 */
    private static final Pattern MARKUP =
            Pattern.compile(
                    "(?is)<!--.*?(?:-->|$)|<(script|style)\\b[^<>]{0,8192}>.*?(?:</\\1\\s*>|$)"
                            + "|</?[a-z][^<>]{0,8192}>");

    /** 移除 Markdown 块标记与成对强调标记。 */
    private static final Pattern MARKDOWN =
            Pattern.compile(
                    "(?m)^[ \\t]*(?:#{1,6}[ \\t]+|>[ \\t]*|[-+*][ \\t]+|```[^\\n]*$)|"
                            + "[*_~]{2,}|`");

    /** 行内单字符强调符，避免影响普通单词中的下划线。 */
    private static final Pattern EMPHASIS =
            Pattern.compile("(?<![\\p{L}\\p{N}])([*_])([^*_\\n]{1,4096})\\1(?![\\p{L}\\p{N}])");

    /** Markdown 链接保留显示文本，不带入目标地址。 */
    private static final Pattern LINK =
            Pattern.compile("!?\\[([^]\\n]{0,4096})]\\([^\\n)]{0,4096}\\)");

    /** 有界 UTF-16 修复，避免将代理项和替换字符写入结果。 */
    private static final Pattern BROKEN = Pattern.compile("[\\uFFFD\\uD800-\\uDFFF\\x00]");

    /** {@inheritDoc} */
    @Override
    public String id() {
        return "hub.normalize.text";
    }

    /** {@inheritDoc} */
    @Override
    public PluginDescriptor descriptor() {
        return describe(
                "文本与对话规整",
                "修复文本、统一字形、去除标记并标准化对话角色",
                PluginCapability.ROW,
                Map.of(
                        "textField",
                        field(),
                        "messagesField",
                        field(),
                        "script",
                        choice("KEEP", "SIMPLIFIED", "TRADITIONAL"),
                        "stripMarkup",
                        Map.of("type", "boolean")));
    }

    /** {@inheritDoc} */
    @Override
    public List<DataSample> apply(DataSample sample, PipelineContext context) {
        var config = OperatorValues.config(context, TextNormalizeConfig.class);
        var converter =
                switch (config.getScript()) {
                    case "SIMPLIFIED" -> Transliterator.getInstance("Traditional-Simplified");
                    case "TRADITIONAL" -> Transliterator.getInstance("Simplified-Traditional");
                    default -> null;
                };
        boolean markup = config.isStripMarkup();
        var payload = new LinkedHashMap<>(sample.getPayload());
        var textField = config.getTextField();
        var messagesField = config.getMessagesField();

        if (payload.get(textField) instanceof String text) {
            payload.put(textField, normalize(text, converter, markup));
        }
        if (payload.get(messagesField) instanceof List<?> messages) {
            var output = new ArrayList<>();
            for (var item : messages) {
                if (item instanceof Map<?, ?> message) {
                    var values = new LinkedHashMap<Object, Object>(message);
                    var role = values.get("role");

                    if (role instanceof String name) {
                        values.replace("role", role(name));
                    }

                    var content = values.get("content");

                    if (content instanceof String text) {
                        values.replace("content", normalize(text, converter, markup));
                    }
                    output.add(values);
                } else {
                    output.add(item);
                }
            }
            payload.put(messagesField, output);
        }

        return List.of(OperatorValues.copy(sample, payload, sample.getTags()));
    }

    /**
     * 处理已解码文本中的损坏字符、字形及常见标记。
     *
     * @param text 原文本。
     * @param converter 可选繁简转换器。
     * @param markup 是否移除标记。
     * @return 规整文本。
     */
    private String normalize(
            String text,
            Transliterator converter,
            boolean markup) {
        String result =
                Normalizer.normalize(BROKEN.matcher(text).replaceAll(""), Normalizer.Form.NFKC)
                        .replace("\r\n", "\n")
                        .replace('\r', '\n');

        if (markup) {
            result = stripMarkup(result);
        }
        if (converter != null) {
            result = converter.transliterate(result);
        }

        return result.strip();
    }

    /**
     * 清除嵌套标记，直到输出稳定，异常嵌套时显式失败。
     *
     * @param text 已规整字形的文本。
     * @return 可稳定重放的纯文本。
     */
    private String stripMarkup(String text) {
        var result = text.strip();
        for (int depth = 0; depth < 8; depth++) {
            var next = LINK.matcher(result).replaceAll("$1");
            next = MARKUP.matcher(next).replaceAll("");
            next = MARKDOWN.matcher(next).replaceAll("");
            next = EMPHASIS.matcher(next).replaceAll("$2").strip();

            if (next.equals(result)) {
                return result;
            }
            result = next;
        }
        throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_MARKUP_NESTING_LIMIT");
    }

    /**
     * 映射常见对话角色，未知角色保留其规整名称。
     *
     * @param value 原角色。
     * @return 规范角色。
     */
    private String role(String value) {
        String normalized = value.strip().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "human", "用户", "使用者" -> "user";
            case "bot", "ai", "gpt", "助手", "助理" -> "assistant";
            case "系统", "系統" -> "system";
            case "function", "工具" -> "tool";
            default -> normalized;
        };
    }
}
