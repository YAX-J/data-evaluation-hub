package com.hub.eval.evaluator.deterministic;

import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.EvalMode;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.model.DataSample;
import com.hub.core.spi.eval.PointwiseEvaluator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import com.hub.core.vo.eval.MetricScore;
import com.hub.core.vo.sut.PredictionResult;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 星笺指定来源抽取题的确定性评判器。候选片段按一基编号寻址，拒答按冻结模板核验。 */
@Component
public final class StellarCitationEvaluator implements PointwiseEvaluator, PluginDescriptorProvider {

    /** 编号必须独占段尾，限制位数以免超出整数范围。 */
    private static final Pattern END = Pattern.compile(" \\[([1-9][0-9]{0,8})\\]\\z");

    /** 同一段中不允许再夹带未核对的编号。 */
    private static final Pattern NUMBER = Pattern.compile("\\[[0-9]+\\]");

    /** 与原句核验脚本一致，允许忽略排版空白。 */
    private static final Pattern SPACE = Pattern.compile("[\\s\\uFEFF]+", Pattern.UNICODE_CHARACTER_CLASS);

    /** 冻结到套件中的判定开关。 */
    private static final Map<String, Object> OPTIONS = Map.of(
            "ignoreWhitespace", Map.of("type", "boolean", "default", true),
            "requireSourceVersion", Map.of("type", "boolean", "default", false));

    /** {@inheritDoc} */
    @Override
    public String id() {
        return "hub.metric.stellar-citation";
    }

    /** {@inheritDoc} */
    @Override
    public String version() {
        return "1.0.0";
    }

    /** {@inheritDoc} */
    @Override
    public EvalMode evalMode() {
        return EvalMode.POINTWISE;
    }

    /** {@inheritDoc} */
    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor(id(), version(), "星笺正文引用", "核对逐段原句、指定来源、证据覆盖和拒答正文",
                PluginKind.EVALUATOR, PluginCapability.POINTWISE,
                Map.of("type", "object", "properties", OPTIONS, "additionalProperties", false));
    }

    /** {@inheritDoc} */
    @Override
    public MetricScore evaluate(DataSample sample, PredictionResult prediction, EvaluationContext context) {
        var options = context.getParameters();
        if (!OPTIONS.keySet().containsAll(options.keySet())
                || options.values().stream().anyMatch(value -> !(value instanceof Boolean))) {
            throw new IllegalArgumentException("星笺引用评判参数无效");
        }
        if (!(sample.getPayload().get("gold") instanceof Map<?, ?> gold)
                || !(gold.get("answerable") instanceof Boolean answerable)) {
            throw new IllegalArgumentException("缺少星笺作答预期");
        }
        var output = prediction.getOutput();
        if (!(output.get("answer") instanceof String answer) || answer.isBlank()) {
            return score(false, "正文为空或类型错误");
        }
        boolean refused = "refused".equals(output.get("doneReason"));
        if (!answerable) {
            if (!refused || !Boolean.FALSE.equals(output.get("evidenceSufficient"))) {
                return score(false, "应拒答却作答或状态矛盾");
            }
            // 检索可能返回候选片段。只核对拒答正文，不能仅凭前缀放过附加的无依据断言。
            var refusals = texts(gold.get("refusals"));
            return refusals.contains(answer.strip()) ? score(true, "拒答状态与正文符合预期")
                    : score(false, "拒答正文不符合冻结模板或夹带其他内容");
        }
        if (refused) {
            return score(false, "可答题误拒答");
        }
        if (!"stop".equals(output.get("doneReason")) || !Boolean.TRUE.equals(output.get("evidenceSufficient"))) {
            return score(false, "未完整作答或证据状态矛盾");
        }
        if (!(output.get("citations") instanceof List<?> citations) || citations.isEmpty()) {
            return score(false, "缺少引用片段");
        }
        boolean compact = Boolean.TRUE.equals(options.getOrDefault("ignoreWhitespace", true));
        boolean requireVersion = Boolean.TRUE.equals(options.get("requireSourceVersion"));
        return checkParagraphs(gold, answer, citations, compact, requireVersion);
    }

    /**
     * 按文章分别追踪尚未覆盖的证据，禁止用另一来源的相同文本补齐本篇证据。
     *
     * @param gold 样本评判专用数据。
     * @param answer 模型正文。
     * @param citations 有序候选片段。
     * @param compact 是否忽略排版空白。
     * @param requireVersion 是否要求返回片段显式携带来源版本。
     * @return 只含固定原因的评分。
     */
    private MetricScore checkParagraphs(
            Map<?, ?> gold, String answer, List<?> citations, boolean compact, boolean requireVersion) {
        if (!(gold.get("sources") instanceof List<?> sources) || sources.isEmpty()) {
            throw new IllegalArgumentException("缺少冻结来源");
        }
        var versions = new HashMap<String, String>();
        var remaining = new HashMap<String, Set<String>>();
        for (Object item : sources) {
            if (!(item instanceof Map<?, ?> source) || !"post".equals(source.get("kind"))
                    || !(source.get("version") instanceof String version) || version.isBlank()) {
                throw new IllegalArgumentException("冻结来源类型或版本无效");
            }
            String id = articleId(source.get("id"));
            if (id == null || versions.putIfAbsent(id, version) != null) {
                throw new IllegalArgumentException("冻结来源编号无效或重复");
            }
            var quotes = new HashSet<String>();
            for (Object quote : texts(source.get("quotes"))) {
                quotes.add(normalize((String) quote, compact));
            }
            remaining.put(id, quotes);
        }

        for (String paragraph : answer.replace("\r\n", "\n").split("\n\n", -1)) {
            var marker = END.matcher(paragraph);
            if (!marker.find()) {
                return score(false, "段尾缺少引用编号或编号格式错误");
            }
            String text = paragraph.substring(0, marker.start());
            if (text.isBlank() || NUMBER.matcher(text).find()) {
                return score(false, "段落为空或含额外编号");
            }
            int index = Integer.parseInt(marker.group(1)) - 1;
            if (index >= citations.size()) {
                return score(false, "正文引用编号越界");
            }
            if (!(citations.get(index) instanceof Map<?, ?> part) || !"post".equals(part.get("kind"))) {
                return score(false, "引用片段类型错误");
            }
            String id = articleId(part.get("postId"));
            if (id == null || !versions.containsKey(id)) {
                return score(false, "引用未指向指定文章");
            }
            // 当前星笺由运行前的来源证明核对版本。响应一旦提供版本，必须与冻结值一致。
            if ((requireVersion || part.containsKey("version")) && !versions.get(id).equals(part.get("version"))) {
                return score(false, "引用来源版本缺失或不符");
            }
            String quote = normalize(text, compact);
            if (quote.isEmpty() || !(part.get("snippet") instanceof String snippet)
                    || !normalize(snippet, compact).contains(quote)) {
                return score(false, "正文原句不在引用片段中");
            }
            remaining.get(id).removeIf(quote::contains);
        }
        if (remaining.values().stream().anyMatch(set -> !set.isEmpty())) {
            return score(false, "回答未覆盖全部冻结证据");
        }
        return score(true, "正文引用与冻结证据一致");
    }

    /**
     * 样本分片会将 20 规范化为 2E+1，跨服务反序列化还可能变为 20.0。
     * 只接受可精确还原的正整数或规范十进制编号，不截断小数。
     *
     * @param value 来源或响应中的文章编号。
     * @return 规范编号，无效时为空。
     */
    private String articleId(Object value) {
        if (value instanceof String text) {
            return text.matches("[1-9][0-9]*") ? text : null;
        }
        if (!(value instanceof Number number)) {
            return null;
        }
        try {
            long id = new BigDecimal(number.toString()).longValueExact();
            return id > 0 ? Long.toString(id) : null;
        } catch (ArithmeticException | NumberFormatException exception) {
            return null;
        }
    }

    /**
     * 拒绝空金标，避免把缺失的评判依据当成预测成功。
     *
     * @param value 冻结原句或允许的完整拒答语句。
     * @return 非空文本列表。
     */
    private List<?> texts(Object value) {
        if (!(value instanceof List<?> items) || items.isEmpty()
                || items.stream().anyMatch(item -> !(item instanceof String text) || normalize(text, true).isEmpty())) {
            throw new IllegalArgumentException("冻结证据或拒答模板无效");
        }
        return items;
    }

    /**
     * 保留标点和字序，按配置处理空白。
     *
     * @param text 待核对文本。
     * @param compact 是否移除空白。
     * @return 比较文本。
     */
    private String normalize(String text, boolean compact) {
        return compact ? SPACE.matcher(text).replaceAll("") : text;
    }

    /**
     * 仅输出二值分数及安全原因，不回显题面或正文。
     *
     * @param passed 是否通过。
     * @param reason 规则判定原因。
     * @return 单点评分。
     */
    private MetricScore score(boolean passed, String reason) {
        double value = passed ? 1.0 : 0.0;
        return new MetricScore(id(), value, value, passed, reason);
    }
}
