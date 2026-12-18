package com.hub.eval.evaluator.deterministic;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.EvalMode;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.enums.SutCapability;
import com.hub.core.model.DataSample;
import com.hub.core.spi.eval.PointwiseEvaluator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import com.hub.core.vo.eval.MetricScore;
import com.hub.core.vo.sut.PredictionResult;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 注册面向开源 Agent 工具调用轨迹与步数效率的确定性评判器。
 */
@Configuration(proxyBeanMethods = false)
public class AgentMetrics {

    /** 轨迹最大允许步数上界。 */
    private static final int MAX_TRACE_STEPS = 256;

    /** 单步参数 JSON 最大字符数。 */
    private static final int MAX_ARG_CHARS = 32768;

    /** JSON Schema 受限关键字黑名单，阻止外部网络解析与非线性正则。 */
    private static final Set<String> RESTRICTED_SCHEMA_KEYS = Set.of(
            "$ref", "$dynamicRef", "$recursiveRef", "$id", "$schema", "pattern", "patternProperties", "format");

    /** 离线 JSON 解码器。 */
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 固定 JSON Schema 2020-12 工厂。 */
    private static final JsonSchemaFactory SCHEMAS = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);

    /** 有界缓存已通过安全检查的参数 Schema。 */
    private static final Map<String, JsonSchema> VALIDATORS = new LinkedHashMap<>(64, 0.75f, true);

    /**
     * 注册 Agent 工具选择与参数契约准确率评判器。
     *
     * @return 工具准确率单点评判器。
     */
    @Bean
    public PointwiseEvaluator agentToolAccuracy() {
        return new ToolAccuracyEvaluator();
    }

    /**
     * 注册 Agent 轨迹步数预算与死循环效率评判器。
     *
     * @return 步数效率单点评判器。
     */
    @Bean
    public PointwiseEvaluator agentStepEfficiency() {
        return new StepEfficiencyEvaluator();
    }

    /**
     * 解析并缓存离线受限 JSON Schema。
     *
     * @param specification Schema 定义映射。
     * @return 编译后的离线校验器。
     */
    private static JsonSchema schemaValidator(Map<?, ?> specification) {
        JsonNode root = JSON.valueToTree(specification);
        String key = root.toString();
        if (key.length() > 65536) {
            throw new IllegalArgumentException("METRIC_SCHEMA_INVALID");
        }
        synchronized (VALIDATORS) {
            JsonSchema cached = VALIDATORS.get(key);
            if (cached != null) {
                return cached;
            }
        }
        checkSchema(root, 0);
        JsonSchema compiled;
        try {
            compiled = SCHEMAS.getSchema(root);
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("METRIC_SCHEMA_INVALID");
        }
        synchronized (VALIDATORS) {
            if (!VALIDATORS.containsKey(key) && VALIDATORS.size() >= 256) {
                VALIDATORS.remove(VALIDATORS.keySet().iterator().next());
            }
            VALIDATORS.put(key, compiled);
        }
        return compiled;
    }

    /**
     * 递归检查 Schema 深度与受限关键字。
     *
     * @param node 当前 Schema 节点。
     * @param depth 当前嵌套深度。
     */
    private static void checkSchema(JsonNode node, int depth) {
        if (depth > 24) {
            throw new IllegalArgumentException("METRIC_SCHEMA_INVALID");
        }
        node.fields().forEachRemaining(field -> {
            if (RESTRICTED_SCHEMA_KEYS.contains(field.getKey())) {
                throw new IllegalArgumentException("METRIC_SCHEMA_INVALID");
            }
        });
        node.forEach(child -> checkSchema(child, depth + 1));
    }

    /**
     * 从预测轨迹提取标准化工具步骤列表。
     *
     * @param prediction 模型预测快照。
     * @return 标准化工具步骤。
     */
    private static List<ToolCallStep> parseTrace(PredictionResult prediction) {
        List<Map<String, Object>> rawTrace = prediction.getTrace();
        if (rawTrace == null || rawTrace.isEmpty()) {
            return List.of();
        }
        if (rawTrace.size() > MAX_TRACE_STEPS) {
            throw new IllegalArgumentException("METRIC_INPUT_TOO_LONG");
        }
        var steps = new ArrayList<ToolCallStep>(rawTrace.size());
        for (Map<String, Object> entry : rawTrace) {
            if (entry == null) {
                throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
            }
            steps.add(parseStep(entry));
        }
        return steps;
    }

    /**
     * 解析单步工具名称、结构化参数与错误标记。
     *
     * @param entry 单条轨迹映射。
     * @return 标准化步骤。
     */
    private static ToolCallStep parseStep(Map<String, Object> entry) {
        Object rawName = entry.get("name");
        Object rawArgs = entry.containsKey("arguments")
                ? entry.get("arguments")
                : entry.getOrDefault("args", entry.get("input"));
        if (rawName == null) {
            rawName = entry.getOrDefault("tool", entry.get("tool_name"));
        }
        if (rawName == null && entry.get("function") instanceof Map<?, ?> fn) {
            rawName = fn.get("name");
            if (rawArgs == null) {
                rawArgs = fn.get("arguments");
            }
        }
        String name = rawName instanceof String text && !text.isBlank() ? text.strip() : "";
        if (name.length() > 128) {
            throw new IllegalArgumentException("METRIC_INPUT_TOO_LONG");
        }

        JsonNode argsNode = JSON.createObjectNode();
        boolean argsMalformed = false;
        if (rawArgs instanceof String text) {
            if (text.length() > MAX_ARG_CHARS) {
                throw new IllegalArgumentException("METRIC_INPUT_TOO_LONG");
            }
            if (!text.isBlank()) {
                try {
                    argsNode = JSON.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(text);
                } catch (JsonProcessingException malformed) {
                    argsMalformed = true;
                    argsNode = JSON.nullNode();
                }
            }
        } else if (rawArgs != null) {
            argsNode = JSON.valueToTree(rawArgs);
            if (argsNode.toString().length() > MAX_ARG_CHARS) {
                throw new IllegalArgumentException("METRIC_INPUT_TOO_LONG");
            }
        }

        String status = String.valueOf(entry.getOrDefault("status", ""));
        boolean failed = "error".equalsIgnoreCase(status)
                || "failed".equalsIgnoreCase(status)
                || Boolean.FALSE.equals(entry.get("success"))
                || (entry.get("error") instanceof String err && !err.isBlank());
        return new ToolCallStep(name, argsNode, argsMalformed, failed);
    }

    /**
     * 计算两个序列的最长公共子序列长度。
     *
     * @param actual 实际调用工具序列。
     * @param expected 预期调用工具序列。
     * @return 最长公共子序列长度。
     */
    private static int lcsLength(List<String> actual, List<String> expected) {
        int[] dp = new int[expected.size() + 1];
        for (String item : actual) {
            int diagonal = 0;
            for (int index = 1; index <= expected.size(); index++) {
                int previous = dp[index];
                if (Objects.equals(item, expected.get(index - 1))) {
                    dp[index] = diagonal + 1;
                } else {
                    dp[index] = Math.max(dp[index - 1], previous);
                }
                diagonal = previous;
            }
        }
        return dp[expected.size()];
    }

    /**
     * 计算两个多重集合的交集大小。
     *
     * @param actual 实际工具名列表。
     * @param expected 预期工具名列表。
     * @return 多重集合重叠计数。
     */
    private static int multisetOverlap(List<String> actual, List<String> expected) {
        var counts = new HashMap<String, Integer>();
        for (String name : expected) {
            counts.merge(name, 1, Integer::sum);
        }
        int hits = 0;
        for (String name : actual) {
            Integer remaining = counts.get(name);
            if (remaining != null && remaining > 0) {
                hits++;
                counts.put(name, remaining - 1);
            }
        }
        return hits;
    }

    /** 标准化单步工具调用载体。 */
    private static final class ToolCallStep {

        /** 工具名称。 */
        private final String name;

        /** 结构化参数节点。 */
        private final JsonNode arguments;

        /** 参数 JSON 字符串是否无法解析。 */
        private final boolean argumentsMalformed;

        /** 步骤是否执行报错。 */
        private final boolean failed;

        /**
         * 构造标准化工具调用步骤。
         *
         * @param name 工具名称。
         * @param arguments 参数 JSON。
         * @param argumentsMalformed 参数是否解析失败。
         * @param failed 步骤是否报错。
         */
        private ToolCallStep(String name, JsonNode arguments, boolean argumentsMalformed, boolean failed) {
            this.name = name;
            this.arguments = arguments;
            this.argumentsMalformed = argumentsMalformed;
            this.failed = failed;
        }

        /**
         * 生成用于相邻死循环判定的按键名排序规范签名。
         *
         * @return 规范化工具与参数签名。
         */
        private String signature() {
            return name + ":" + (argumentsMalformed ? "<malformed>" : canonicalNode(arguments));
        }

        /**
         * 将 JSON 节点按键名排序序列化，消除字段顺序差异。
         *
         * @param node JSON 节点。
         * @return 规范化文本。
         */
        private static String canonicalNode(JsonNode node) {
            if (node == null || node.isNull()) {
                return "null";
            }
            if (node.isObject()) {
                var names = new ArrayList<String>();
                node.fieldNames().forEachRemaining(names::add);
                names.sort(String::compareTo);
                var sb = new StringBuilder("{");
                for (int i = 0; i < names.size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    String key = names.get(i);
                    sb.append('"').append(key).append("\":").append(canonicalNode(node.get(key)));
                }
                return sb.append('}').toString();
            }
            if (node.isArray()) {
                var sb = new StringBuilder("[");
                for (int i = 0; i < node.size(); i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append(canonicalNode(node.get(i)));
                }
                return sb.append(']').toString();
            }
            return node.toString();
        }
    }

    /** 预期工具项及可选参数契约。 */
    private static final class ExpectedTool {

        /** 预期工具名。 */
        private final String name;

        /** 可选离线参数 Schema。 */
        private final JsonSchema validator;

        /**
         * 构造预期工具项。
         *
         * @param name 工具名。
         * @param validator 可选校验器。
         */
        private ExpectedTool(String name, JsonSchema validator) {
            this.name = name;
            this.validator = validator;
        }
    }

    /** 核验工具选择匹配度与工具调用参数 Schema 合法性的评判器。 */
    private static final class ToolAccuracyEvaluator implements PointwiseEvaluator, PluginDescriptorProvider {

        /** 参数配置 Schema。 */
        private static final Map<String, Object> OPTIONS = Map.of(
                "matchMode", Map.of("type", "string", "enum", List.of("set_f1", "subsequence", "exact_sequence"),
                        "default", "set_f1"),
                "validateArgs", Map.of("type", "boolean", "default", false),
                "passThreshold", Map.of("type", "number", "minimum", 0, "maximum", 1, "default", 1.0));

        /** {@inheritDoc} */
        @Override
        public String id() {
            return "hub.metric.agent-tool-accuracy";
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
            return new PluginDescriptor(id(), version(), "Agent 工具调用准确率",
                    "核对工具选择集合、调用顺序与工具参数 Schema 合法性",
                    PluginKind.EVALUATOR, PluginCapability.POINTWISE,
                    Map.of("type", "object", "properties", OPTIONS, "additionalProperties", false),
                    Set.of(SutCapability.TOOL_CALL));
        }

        /** {@inheritDoc} */
        @Override
        public MetricScore evaluate(DataSample sample, PredictionResult prediction, EvaluationContext context) {
            Map<String, Object> params = context.getParameters();
            if (!OPTIONS.keySet().containsAll(params.keySet())) {
                throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
            }
            Object rawMode = params.getOrDefault("matchMode", "set_f1");
            if (!(rawMode instanceof String mode)
                    || !Set.of("set_f1", "subsequence", "exact_sequence").contains(mode)) {
                throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
            }
            Object rawValidate = params.getOrDefault("validateArgs", false);
            if (!(rawValidate instanceof Boolean validateArgs)) {
                throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
            }
            Object rawThreshold = params.getOrDefault("passThreshold", 1.0);
            if (!(rawThreshold instanceof Number thresholdNum)
                    || !Double.isFinite(thresholdNum.doubleValue())
                    || thresholdNum.doubleValue() <= 0
                    || thresholdNum.doubleValue() > 1.0) {
                throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
            }
            double threshold = thresholdNum.doubleValue();

            List<ExpectedTool> expected = parseExpected(sample.getPayload(), validateArgs);
            List<ToolCallStep> steps = parseTrace(prediction);
            if (expected.isEmpty()) {
                boolean noCalls = steps.isEmpty();
                double score = noCalls ? 1.0 : 0.0;
                return new MetricScore(id(), score, score, noCalls,
                        noCalls ? "按预期未触发多余工具调用" : "不应调用工具但产生了工具轨迹");
            }
            if (steps.isEmpty()) {
                return new MetricScore(id(), 0.0, 0.0, false, "未产生任何工具调用轨迹");
            }

            var schemasByTool = new HashMap<String, List<JsonSchema>>();
            var expectedNames = new ArrayList<String>(expected.size());
            for (ExpectedTool item : expected) {
                expectedNames.add(item.name);
                if (item.validator != null) {
                    schemasByTool.computeIfAbsent(item.name, ignored -> new ArrayList<>()).add(item.validator);
                }
            }

            var validActualNames = new ArrayList<String>();
            int invalidArgSteps = 0;
            for (ToolCallStep step : steps) {
                if (step.name.isEmpty()) {
                    invalidArgSteps++;
                    continue;
                }
                if (validateArgs) {
                    if (step.argumentsMalformed) {
                        invalidArgSteps++;
                        continue;
                    }
                    List<JsonSchema> validators = schemasByTool.get(step.name);
                    if (validators != null && !validators.isEmpty()) {
                        boolean anyValid = validators.stream()
                                .anyMatch(validator -> validator.validate(step.arguments).isEmpty());
                        if (!anyValid) {
                            invalidArgSteps++;
                            continue;
                        }
                    }
                }
                validActualNames.add(step.name);
            }

            int denominator = steps.size() + expectedNames.size();
            double value = switch (mode) {
                case "exact_sequence" -> invalidArgSteps == 0 && validActualNames.equals(expectedNames) ? 1.0 : 0.0;
                case "subsequence" -> denominator == 0
                        ? 1.0
                        : (2.0 * lcsLength(validActualNames, expectedNames)) / denominator;
                default -> denominator == 0
                        ? 1.0
                        : (2.0 * multisetOverlap(validActualNames, expectedNames)) / denominator;
            };
            double bounded = Math.clamp(value, 0.0, 1.0);
            boolean passed = bounded >= threshold && (!validateArgs || invalidArgSteps == 0);
            String reason;
            if (invalidArgSteps > 0) {
                reason = "工具调用参数不符合契约或缺少工具名";
            } else if (passed) {
                reason = "工具调用轨迹符合预期";
            } else {
                reason = "工具选择或调用顺序与预期存在偏差";
            }
            return new MetricScore(id(), bounded, bounded, passed, reason);
        }

        /**
         * 从样本载荷解析预期工具定义。
         *
         * @param payload 样本载荷。
         * @param validateArgs 是否校验参数 Schema。
         * @return 预期工具序列。
         */
        private List<ExpectedTool> parseExpected(Map<String, Object> payload, boolean validateArgs) {
            Object raw = payload.containsKey("expected_tools")
                    ? payload.get("expected_tools")
                    : payload.get("expectedTools");
            if (!(raw instanceof List<?> items)) {
                throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
            }
            if (items.size() > MAX_TRACE_STEPS) {
                throw new IllegalArgumentException("METRIC_INPUT_TOO_LONG");
            }
            var result = new ArrayList<ExpectedTool>(items.size());
            for (Object item : items) {
                if (item instanceof String name && !name.isBlank() && name.length() <= 128) {
                    result.add(new ExpectedTool(name.strip(), null));
                } else if (item instanceof Map<?, ?> spec
                        && spec.get("name") instanceof String name
                        && !name.isBlank()
                        && name.length() <= 128) {
                    JsonSchema validator = null;
                    if (spec.containsKey("schema") && spec.get("schema") != null) {
                        if (!(spec.get("schema") instanceof Map<?, ?> schemaMap)) {
                            throw new IllegalArgumentException("METRIC_SCHEMA_INVALID");
                        }
                        if (validateArgs) {
                            validator = schemaValidator(schemaMap);
                        } else {
                            checkSchema(JSON.valueToTree(schemaMap), 0);
                        }
                    }
                    result.add(new ExpectedTool(name.strip(), validator));
                } else {
                    throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
                }
            }
            return result;
        }
    }

    /** 评估 Agent 工具调用步数预算、错误率与连续重复死循环的评判器。 */
    private static final class StepEfficiencyEvaluator implements PointwiseEvaluator, PluginDescriptorProvider {

        /** 参数配置 Schema。 */
        private static final Map<String, Object> OPTIONS = Map.of(
                "maxSteps", Map.of("type", "integer", "minimum", 1, "maximum", MAX_TRACE_STEPS, "default", 15),
                "maxConsecutiveRepeats", Map.of("type", "integer", "minimum", 1, "maximum", 32, "default", 2),
                "errorPenalty", Map.of("type", "number", "minimum", 0, "maximum", 1, "default", 0.15));

        /** {@inheritDoc} */
        @Override
        public String id() {
            return "hub.metric.agent-step-efficiency";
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
            return new PluginDescriptor(id(), version(), "Agent 轨迹步数效率",
                    "检测工具调用步数超限、连续重复死循环与执行报错惩罚",
                    PluginKind.EVALUATOR, PluginCapability.POINTWISE,
                    Map.of("type", "object", "properties", OPTIONS, "additionalProperties", false),
                    Set.of(SutCapability.TOOL_CALL));
        }

        /** {@inheritDoc} */
        @Override
        public MetricScore evaluate(DataSample sample, PredictionResult prediction, EvaluationContext context) {
            Map<String, Object> params = context.getParameters();
            if (!OPTIONS.keySet().containsAll(params.keySet())) {
                throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
            }
            int maxSteps = positiveInt(params.getOrDefault("maxSteps", 15), MAX_TRACE_STEPS);
            int maxRepeats = positiveInt(params.getOrDefault("maxConsecutiveRepeats", 2), 32);
            Object rawPenalty = params.getOrDefault("errorPenalty", 0.15);
            if (!(rawPenalty instanceof Number penaltyNum)
                    || !Double.isFinite(penaltyNum.doubleValue())
                    || penaltyNum.doubleValue() < 0.0
                    || penaltyNum.doubleValue() > 1.0) {
                throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
            }
            double errorPenalty = penaltyNum.doubleValue();

            List<ToolCallStep> steps = parseTrace(prediction);
            if (steps.isEmpty()) {
                return new MetricScore(id(), 1.0, 0.0, true, "未产生冗余或异常工具步骤");
            }

            int errors = 0;
            int maxStreak = 1;
            int currentStreak = 0;
            String previousSig = null;
            for (ToolCallStep step : steps) {
                if (step.failed || step.argumentsMalformed) {
                    errors++;
                }
                String sig = step.signature();
                if (sig.equals(previousSig)) {
                    currentStreak++;
                    maxStreak = Math.max(maxStreak, currentStreak);
                } else {
                    previousSig = sig;
                    currentStreak = 1;
                }
            }

            boolean loopDetected = maxStreak > maxRepeats;
            boolean overBudget = steps.size() > maxSteps;
            double base = overBudget ? (double) maxSteps / steps.size() : 1.0;
            if (loopDetected) {
                base *= (double) maxRepeats / maxStreak;
            }
            double score = Math.clamp(base - errors * errorPenalty, 0.0, 1.0);
            boolean passed = !loopDetected && !overBudget && errors == 0;
            String reason;
            if (loopDetected) {
                reason = "检测到连续重复工具调用（疑似死循环）";
            } else if (overBudget) {
                reason = "工具调用步数超出预算";
            } else if (errors > 0) {
                reason = "工具执行包含失败或非法参数步骤";
            } else {
                reason = "轨迹步数与执行效率正常";
            }
            return new MetricScore(id(), score, (double) steps.size(), passed, reason);
        }

        /**
         * 校验正整数参数范围。
         *
         * @param raw 原始参数值。
         * @param upper 最大允许上界。
         * @return 校验后的正整数。
         */
        private int positiveInt(Object raw, int upper) {
            if (!(raw instanceof Number number)
                    || number.doubleValue() != number.intValue()
                    || number.intValue() < 1
                    || number.intValue() > upper) {
                throw new IllegalArgumentException("METRIC_CONFIG_INVALID");
            }
            return number.intValue();
        }
    }
}
