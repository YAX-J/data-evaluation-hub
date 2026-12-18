package com.hub.eval.evaluator.deterministic;

import com.networknt.schema.JsonSchema;
import java.util.LinkedHashMap;
import java.util.function.Supplier;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.re2j.Pattern;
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
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 为每项确定性指标注册独立的 Spring SPI 实例。 */
@Configuration(proxyBeanMethods = false)
public class ObjectiveMetrics {

    /** 文本分词保留中日韩单字与词形，满足可复现的多语言比较。 */
    private static final Pattern TOKEN = Pattern.compile("[\\p{Han}\\p{Hiragana}\\p{Katakana}]|[\\p{L}\\p{N}]+|[^\\s]");

    /** 指标 JSON 解码器。 */
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 按访问顺序淘汰编译产物，限制每类键数。 */
    private static final Map<String, Pattern> PATTERNS = new LinkedHashMap<>(64, 0.75f, true);

    /** 仅缓存通过离线安全校验的 Schema。 */
    private static final Map<String, JsonSchema> VALIDATORS = new LinkedHashMap<>(64, 0.75f, true);

    /**
     * 并发复用编译结果，昂贵编译在锁外执行。
     *
     * @param <T> 编译类型。
     * @param cache 缓存。
     * @param key 有界规范内容。
     * @param factory 编译操作。
     * @return 编译产物。
     */
    private static <T> T cached(Map<String, T> cache, String key, Supplier<T> factory) {
        synchronized (cache) {
            T previous = cache.get(key);
            if (previous != null) {
                return previous;
            }
        }
        T compiled = factory.get();
        synchronized (cache) {
            if (!cache.containsKey(key) && cache.size() >= 512) {
                cache.remove(cache.keySet().iterator().next());
            }
            cache.put(key, compiled);
        }
        return compiled;
    }

    /** 固定 JSON Schema 版本。 */
    private static final JsonSchemaFactory SCHEMAS = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);

    /** @return 精确匹配。 */
    @Bean
    public PointwiseEvaluator exactMatch() {
        return new Metric("exact-match", ObjectiveMetrics::exact);
    }

    /** @return 多重集合 Token F1。 */
    @Bean
    public PointwiseEvaluator tokenF1() {
        return new Metric("token-f1", (value, reference, parameters) -> overlap(tokens(value, parameters), tokens(reference, parameters)));
    }

    /** @return 句级 BLEU。 */
    @Bean
    public PointwiseEvaluator bleu() {
        return new Metric("bleu", (value, reference, parameters) -> bleu(tokens(value, parameters), tokens(reference, parameters)));
    }

    /** @return ROUGE-L。 */
    @Bean
    public PointwiseEvaluator rouge() {
        return new Metric("rouge-l", (value, reference, parameters) -> rouge(tokens(value, parameters), tokens(reference, parameters)));
    }

    /** @return 正则规则。 */
    @Bean
    public PointwiseEvaluator regex() {
        return new Metric("regex", (value, reference, parameters) -> {
            Pattern pattern;
            try {
                String expression = text(parameters.get("pattern"), 1024);
                pattern = cached(PATTERNS, expression, () -> Pattern.compile(expression));
            } catch (RuntimeException invalid) {
                throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
            }
            return pattern.matcher(text(value, 32768)).matches() ? 1 : 0;
        });
    }

    /** @return JSON Schema 合法性。 */
    @Bean
    public PointwiseEvaluator schemaValidity() {
        return new Metric("json-schema", ObjectiveMetrics::schema);
    }

    /** @return 单标签准确率或标签集精确准确率。 */
    @Bean
    public PointwiseEvaluator accuracy() {
        return new Metric("accuracy", (value, reference, parameters) -> labels(value).equals(labels(reference)) ? 1 : 0);
    }

    /** @return 分类精确率。 */
    @Bean
    public PointwiseEvaluator precision() {
        return new Metric("precision", (value, reference, parameters) -> classification(value, reference, "precision"));
    }

    /** @return 分类召回率。 */
    @Bean
    public PointwiseEvaluator recall() {
        return new Metric("recall", (value, reference, parameters) -> classification(value, reference, "recall"));
    }

    /** @return 分类 F1。 */
    @Bean
    public PointwiseEvaluator f1() {
        return new Metric("f1", (value, reference, parameters) -> classification(value, reference, "f1"));
    }

    /** @return 截断平均倒数排名单样本值。 */
    @Bean
    public PointwiseEvaluator mrr() {
        return new Metric("mrr-at-k", (value, reference, parameters) -> ranking(value, reference, parameters, "mrr"));
    }

    /** @return 截断归一化折损累计增益。 */
    @Bean
    public PointwiseEvaluator ndcg() {
        return new Metric("ndcg-at-k", (value, reference, parameters) -> ranking(value, reference, parameters, "ndcg"));
    }

    /** @return 截断检索召回率。 */
    @Bean
    public PointwiseEvaluator recallAtK() {
        return new Metric("recall-at-k", (value, reference, parameters) -> ranking(value, reference, parameters, "recall"));
    }

    /**
     * 对字符串做 Unicode 和首尾空白规范化，其他 JSON 值使用结构比较。
     *
     * @param value 预测值。
     * @param reference 参考值。
     * @param parameters 指标参数。
     * @return 是否匹配。
     */
    private static double exact(Object value, Object reference, Map<String, Object> parameters) {
        if (value == null || reference == null) {
            return 0;
        }
        return normalized(value).equals(normalized(reference)) ? 1 : 0;
    }

    /**
     * 验证本地 schema。外部引用及可触发外部解析的标识一律拒绝。
     *
     * @param value 预测 JSON 或 JSON 字符串。
     * @param reference 样本参考 schema。
     * @param parameters 指标参数。
     * @return 合法性。
     */
    private static double schema(Object value, Object reference, Map<String, Object> parameters) {
        Object specification = parameters.getOrDefault("schema", reference);
        if (!(specification instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("METRIC_SCHEMA_INVALID");
        }
        JsonNode root = JSON.valueToTree(specification);
        JsonSchema validator;
        try {
            String key = root.toString();
            if (key.length() > 65536) {
                throw new IllegalArgumentException("METRIC_SCHEMA_INVALID");
            }
            validator = cached(VALIDATORS, key, () -> {
                checkSchema(root, 0);
                return SCHEMAS.getSchema(root);
            });
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("METRIC_SCHEMA_INVALID");
        }
        try {
            JsonNode output = value instanceof String content
                    ? JSON.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                            .readTree(text(content, 32768))
                    : JSON.valueToTree(value);
            return output != null && !output.isMissingNode() && validator.validate(output).isEmpty() ? 1 : 0;
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            return 0;
        }
    }

    /**
     * 禁止外部引用及正则型关键字，避免验证器网络请求或非线性正则执行。
     *
     * @param node 当前 Schema 节点。
     * @param depth 深度。
     */
    private static void checkSchema(JsonNode node, int depth) {
        if (depth > 24) {
            throw new IllegalArgumentException("Schema 嵌套过深");
        }
        node.fields().forEachRemaining(field -> {
            String key = field.getKey();
            // Schema 仅接受自包含结构，远程资源、递归引用和复杂正则关闭。
            if (Set.of("$ref", "$dynamicRef", "$recursiveRef", "$id", "$schema", "pattern",
                    "patternProperties", "format").contains(key)) {
                throw new IllegalArgumentException("Schema 使用了受限关键字");
            }
        });
        node.forEach(child -> checkSchema(child, depth + 1));
    }

    /**
     * 计算标签集的精确率、召回率和 F1。
     *
     * @param value 预测标签。
     * @param reference 金标。
     * @param kind 指标类型。
     * @return 归一化得分。
     */
    private static double classification(Object value, Object reference, String kind) {
        var predicted = labels(value);
        var expected = labels(reference);
        long positive = predicted.stream().filter(expected::contains).count();
        return switch (kind) {
            case "precision" -> ratio(positive, predicted.size());
            case "recall" -> ratio(positive, expected.size());
            default -> ratio(2 * positive, predicted.size() + expected.size());
        };
    }

    /**
     * 计算去重命中的截断检索指标，支持二元或分级相关性。
     *
     * @param value 按排名排序的候选标识。
     * @param reference 金标标识列表或标识到相关度的映射。
     * @param parameters 含可选 k。
     * @param kind 指标名。
     * @return 单样本归一化得分。
     */
    private static double ranking(Object value, Object reference, Map<String, Object> parameters, String kind) {
        if (!(value instanceof List<?> ranked)) {
            throw new IllegalArgumentException("缺少有序预测项");
        }
        Object limit = parameters.getOrDefault("k", 10);
        if (!(limit instanceof Number number) || number.intValue() < 1 || number.intValue() > 1000
                || number.doubleValue() != number.intValue()) {
            throw new IllegalArgumentException("无效的排名截断值");
        }
        int k = number.intValue();
        // 老套件保持指数增益，星笺等直接标注增益的检索集显式选择线性口径。
        Object gainMode = kind.equals("ndcg") ? parameters.getOrDefault("gain", "exponential") : "exponential";
        if (!"linear".equals(gainMode) && !"exponential".equals(gainMode)) {
            throw new IllegalArgumentException("无效的增益模式");
        }
        boolean linear = "linear".equals(gainMode);
        Map<Object, Double> relevant = new HashMap<>();
        if (reference instanceof Map<?, ?> graded) {
            graded.forEach((key, grade) -> {
                if (!(grade instanceof Number rank) || !Double.isFinite(rank.doubleValue())
                        || rank.doubleValue() < 0 || rank.doubleValue() > 32) {
                    throw new IllegalArgumentException("无效的相关度");
                }
                if (rank.doubleValue() > 0) {
                    relevant.put(normalized(key), rank.doubleValue());
                }
            });
        } else {
            labels(reference).forEach(label -> relevant.put(label, 1.0));
        }
        double dcg = 0;
        double reciprocal = 0;
        var seen = new HashSet<>();
        int hits = 0;
        for (int index = 0; index < Math.min(k, ranked.size()); index++) {
            Object id = normalized(ranked.get(index));
            if (seen.add(id) && relevant.containsKey(id)) {
                if (hits++ == 0) {
                    reciprocal = 1.0 / (index + 1);
                }
                dcg += gain(relevant.get(id), index, linear);
            }
        }
        var ideal = relevant.values().stream().sorted(java.util.Comparator.reverseOrder()).limit(k).toList();
        double idcg = 0;
        for (int index = 0; index < ideal.size(); index++) {
            idcg += gain(ideal.get(index), index, linear);
        }
        return switch (kind) {
            case "mrr" -> reciprocal;
            case "recall" -> ratio(hits, relevant.size());
            default -> idcg == 0 ? 0 : Math.min(1, dcg / idcg);
        };
    }

    /**
     * 计算某一位置的折损增益。
     *
     * @param grade 分级相关度。
     * @param position 从零开始的排名。
     * @param linear 是否直接使用相关度作为增益。
     * @return 折损增益。
     */
    private static double gain(double grade, int position, boolean linear) {
        double value = linear ? grade : Math.expm1(grade * Math.log(2));
        return value * Math.log(2) / Math.log(position + 2);
    }

    /**
     * 计算使用有效阶数与零命中加一平滑的句级 BLEU。
     *
     * @param candidate 候选 Token。
     * @param reference 参考 Token。
     * @return 分值。
     */
    private static double bleu(List<String> candidate, List<String> reference) {
        int orders = Math.min(4, candidate.size());
        if (orders == 0 || reference.isEmpty()) {
            return 0;
        }

        double score = 0;
        for (int order = 1; order <= orders; order++) {
            int hits = intersection(ngrams(candidate, order), ngrams(reference, order));
            int total = candidate.size() - order + 1;
            score += Math.log(hits == 0 ? 1.0 / (total + 1) : ratio(hits, total));
        }
        double penalty = Math.min(0, 1.0 - (double) reference.size() / candidate.size());
        return Math.exp(penalty + score / orders);
    }

    /**
     * 计算最长公共子序列的 F1。
     *
     * @param candidate 候选 Token。
     * @param reference 参考 Token。
     * @return ROUGE-L。
     */
    private static double rouge(List<String> candidate, List<String> reference) {
        var lengths = new int[reference.size() + 1];
        for (String token : candidate) {
            int diagonal = 0;
            for (int index = 1; index <= reference.size(); index++) {
                int previous = lengths[index];
                lengths[index] = token.equals(reference.get(index - 1))
                        ? diagonal + 1 : Math.max(lengths[index - 1], previous);
                diagonal = previous;
            }
        }
        return ratio(2 * lengths[reference.size()], candidate.size() + reference.size());
    }

    /**
     * 计算重复项经裁剪的 Token F1。
     *
     * @param candidate 候选 Token。
     * @param reference 参考 Token。
     * @return Token F1。
     */
    private static double overlap(List<String> candidate, List<String> reference) {
        return ratio(2 * intersection(ngrams(candidate, 1), ngrams(reference, 1)), candidate.size() + reference.size());
    }

    /**
     * 计算两个多重集合的交集大小。
     *
     * @param left 左计数。
     * @param right 右计数。
     * @return 裁剪计数。
     */
    private static int intersection(Map<List<String>, Integer> left, Map<List<String>, Integer> right) {
        return left.entrySet().stream()
                .mapToInt(item -> Math.min(item.getValue(), right.getOrDefault(item.getKey(), 0)))
                .sum();
    }

    /**
     * 统计指定阶数的连续 Token。
     *
     * @param values Token 序列。
     * @param size 阶数。
     * @return 多重集合。
     */
    private static Map<List<String>, Integer> ngrams(List<String> values, int size) {
        var counts = new HashMap<List<String>, Integer>();
        for (int index = 0; index + size <= values.size(); index++) {
            counts.merge(values.subList(index, index + size), 1, Integer::sum);
        }
        return counts;
    }

    /**
     * 规范化和分词，限制输入与二次复杂度上界。
     *
     * @param input 输入文本。
     * @param parameters 指标参数。
     * @return Token。
     */
    private static List<String> tokens(Object input, Map<String, Object> parameters) {
        Object limit = parameters.getOrDefault("maxTokens", 2048);
        if (!(limit instanceof Number count) || count.intValue() < 1 || count.intValue() > 8192
                || count.intValue() != count.doubleValue()) {
            throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
        }
        var matcher = TOKEN.matcher(text(input, 32768).toLowerCase(Locale.ROOT));
        var result = new ArrayList<String>();
        while (matcher.find()) {
            if (result.size() == count.intValue()) {
                throw new IllegalArgumentException("METRIC_INPUT_TOO_LONG");
            }
            result.add(matcher.group());
        }
        return result;
    }

    /**
     * 读取单标签或多标签集合。
     *
     * @param value 标签数据。
     * @return 去重标签集合。
     */
    private static Set<Object> labels(Object value) {
        if (value == null) {
            throw new IllegalArgumentException("缺少评测标签");
        }
        if (value instanceof List<?> candidates) {
            var labels = new HashSet<>();
            candidates.forEach(candidate -> labels.add(normalized(candidate)));
            return labels;
        }
        return Set.of(normalized(value));
    }

    /**
     * 规范化字符串值。
     *
     * @param value JSON 值。
     * @return 规范化值。
     */
    private static Object normalized(Object value) {
        return value instanceof String string ? Normalizer.normalize(string.strip(), Normalizer.Form.NFKC) : value;
    }

    /**
     * 获取有界文本。
     *
     * @param value 输入值。
     * @param max 字符上界。
     * @return 字符串。
     */
    private static String text(Object value, int max) {
        if (!(normalized(value) instanceof String string)) {
            throw new IllegalArgumentException("评测值必须是有界文本");
        }
        if (string.length() > max) {
            throw new IllegalArgumentException("METRIC_INPUT_TOO_LONG");
        }
        return string;
    }

    /**
     * 统一零分母语义。
     *
     * @param numerator 分子。
     * @param denominator 分母。
     * @return 比例。
     */
    private static double ratio(long numerator, long denominator) {
        return denominator == 0 ? 0 : (double) numerator / denominator;
    }

    /** 本地客观指标计算函数。 */
    @FunctionalInterface
    private interface Calculation {

        /**
         * 计算有界的单点归一化分值。
         *
         * @param value 预测值。
         * @param reference 金标。
         * @param parameters 规则参数。
         * @return 归一化得分。
         */
        double score(Object value, Object reference, Map<String, Object> parameters);
    }

    /** 为同一套发布契约适配独立指标实现。 */
    @lombok.RequiredArgsConstructor
    private static final class Metric implements PointwiseEvaluator, PluginDescriptorProvider {

        /** 指标短名。 */
        private final String name;

        /** 该指标的唯一实现。 */
        private final Calculation calculation;

        /** {@inheritDoc} */
        @Override
        public String id() {
            return "hub.metric." + name;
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
            return new PluginDescriptor(id(), version(), name, "确定性客观指标", PluginKind.EVALUATOR,
                    PluginCapability.POINTWISE, Map.of("type", "object"));
        }

        /** {@inheritDoc} */
        @Override
        public MetricScore evaluate(DataSample sample, PredictionResult prediction, EvaluationContext context) {
            var output = prediction.getOutput();
            Object value = output.getOrDefault("value", output.getOrDefault("text", output));
            Object reference = sample.getPayload().getOrDefault("reference", sample.getPayload().get("label"));
            double score = calculation.score(value, reference, context.getParameters());
            Object configured = context.getParameters().getOrDefault("threshold", 1);
            if (!(configured instanceof Number threshold) || !Double.isFinite(threshold.doubleValue())
                    || threshold.doubleValue() < 0 || threshold.doubleValue() > 1) {
                throw new IllegalArgumentException("无效的指标通过阈值");
            }
            return new MetricScore(id(), score, score, score >= threshold.doubleValue(), "规则计算完成");
        }
    }
}
