package com.hub.pipeline.operator.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.pipeline.contract.DataSampleService;
import com.hub.pipeline.operator.OperatorState;
import com.hub.pipeline.operator.dedup.ExactDedupOperator;
import com.hub.pipeline.operator.dedup.NearDedupOperator;
import com.hub.pipeline.operator.filter.StratifiedQuotaOperator;
import com.hub.pipeline.operator.filter.TextQualityOperator;
import com.hub.pipeline.operator.normalize.TextNormalizeOperator;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证 D5 算子的可复现输出、分区隔离和脱敏边界。 */
class BuiltinOperatorsTest {

    /** 文本与对话规整重复执行一致，输入对象保持不变。 */
    @Test
    void normalizesTextAndConversationIdempotently() {
        var input =
                sample(
                        "first",
                        Map.of(
                                "prompt",
                                "# Ａ繁體 **測試**\uFFFD <b>內容</b>",
                                "messages",
                                List.of(Map.of("role", "human", "content", "*範例*"))));
        var config = context(Map.of("script", "SIMPLIFIED"));
        var operator = new TextNormalizeOperator();
        var output = operator.apply(input, config).getFirst();
        assertThat(output.getPayload())
                .containsEntry("prompt", "A繁体 测试 内容")
                .containsEntry("messages", List.of(Map.of("role", "user", "content", "范例")));
        assertThat(operator.apply(output, config)).containsExactly(output);
        assertThat(input.getPayload().get("prompt")).isEqualTo("# Ａ繁體 **測試**\uFFFD <b>內容</b>");
        assertThat(output.getSourceLineage()).containsExactly("source-version");
    }

    /** 质量规则覆盖空文本、词库、主语种、噪声和越界长度。 */
    @Test
    void filtersAccordingToQualityRules() {
        var operator = new TextQualityOperator();
        var config =
                context(
                        Map.of(
                                "minLength",
                                4,
                                "maxLength",
                                40,
                                "language",
                                "EN",
                                "blockedTerms",
                                List.of("blocked"),
                                "maxNoisePercent",
                                5));
        var clean = sample("clean", Map.of("prompt", "The text is clear"));
        assertThat(operator.apply(clean, config)).containsExactly(clean);
        assertThat(operator.apply(clean, config)).isEqualTo(operator.apply(clean, config));
        for (var value :
                List.of("", "The Blocked text", "这是测试文本", "The text ☃☃", "the ".repeat(15))) {
            assertThat(operator.apply(sample("dirty", Map.of("prompt", value)), config)).isEmpty();
        }
    }

    /** 精确指纹合并等值数值表示，并记住不同批次的首个样本。 */
    @Test
    void exactDedupKeepsFirstAcrossBatches() {
        var operator = new ExactDedupOperator();
        var state = new OperatorState();
        var first = sample("first", Map.of("prompt", "same", "score", 1));
        var next = sample("next", Map.of("score", 1.0, "prompt", "same"));
        var kept = operator.apply(List.of(first), context(Map.of()), state);
        assertThat(kept).extracting(DataSample::getSampleId).containsExactly("first");
        assertThat(operator.apply(List.of(next), context(Map.of()), state)).isEmpty();
        assertThat(operator.apply(kept, context(Map.of()))).isEqualTo(kept);
    }

    /** 近重复按配置阈值复核，并保持跨批次代表样本。 */
    @Test
    void verifiesJaccardAndPreservesFirstRepresentative() {
        var operator = new NearDedupOperator();
        var first =
                sample(
                        "first",
                        Map.of(
                                "prompt",
                                "one two three four five six seven eight nine ten eleven twelve"));
        var related =
                sample(
                        "related",
                        Map.of(
                                "prompt",
                                "one two three four five six seven eight nine ten eleven other"));
        var stats = new OperatorState();
        var config = context(Map.of("thresholdPercent", 80));
        assertThat(operator.apply(List.of(first), config, stats)).containsExactly(first);
        assertThat(operator.apply(List.of(related), config, stats)).isEmpty();
        var strict = context(Map.of("thresholdPercent", 100));
        var output = operator.apply(List.of(first, related), strict);
        assertThat(output).containsExactly(first, related);
        assertThat(operator.apply(output, strict)).isEqualTo(output);
    }

    /** 分层配额跨批次生效，并拒绝将 GOLD 样本混入 TRAIN。 */
    @Test
    void quotasApplyAcrossBatchesWithoutMixingSplits() {
        var operator = new StratifiedQuotaOperator();
        var context = context(Map.of("labelField", "intent", "limitPerLabel", 1));
        var state = new OperatorState();
        var first = sample("first", Map.of("intent", "a"));
        var second = sample("second", Map.of("intent", "b"));
        var duplicate = sample("third", Map.of("intent", "a"));
        assertThat(operator.apply(List.of(first), context, state)).containsExactly(first);
        assertThat(operator.apply(List.of(duplicate, second), context, state))
                .containsExactly(second);
        assertThat(operator.apply(List.of(first, second), context)).containsExactly(first, second);
        var gold =
                new DataSample(
                        "gold", Modality.TEXT, DataSplit.GOLD, List.of(), List.of(), Map.of());
        assertThatThrownBy(() -> operator.apply(List.of(gold), context))
                .isInstanceOf(HubException.class);
    }

    /** 递归处理字段键、指数表示数字、标签和常见秘密，并验证重跑输出稳定。 */
    @Test
    void masksNestedSensitiveDataAndRetainsStableAudit() {
        var factory = new DataSampleService();
        var input =
                factory.create(
                        new DataSample(
                                "first",
                                Modality.TEXT,
                                DataSplit.TRAIN,
                                List.of("source-version"),
                                List.of("contact=qa@example.test"),
                                Map.of(
                                        "numbers",
                                        List.of(
                                                13800138000L,
                                                "4111 1111 1111 1111",
                                                "11010519491231002X"),
                                        "nested",
                                        Map.of(
                                                "apiKey",
                                                "dummyShortKey",
                                                "host",
                                                "192.168.0.19",
                                                "address@example.test",
                                                "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJmaXh0dXJlIn0.signature"))));
        var operator = new PrivacyRedactionOperator();
        var context = context(Map.of());
        var result = operator.apply(input, context).getFirst();
        assertThat(result.toString())
                .doesNotContain(
                        "13800138000",
                        "4111 1111",
                        "11010519491231002X",
                        "dummyShortKey",
                        "192.168.0.19",
                        "@example.test",
                        "eyJhbGci");
        assertThat(result.getTags()).contains("piiChecked=true", "redactedCount=8");
        assertThat(operator.apply(result, context)).containsExactly(result);
        assertThat(operator.apply(input, context(Map.of("strategy", "DROP")))).isEmpty();
    }

    /** 项目之间密文不同，带认证的密文能在原项目恢复，明文不随输出返回。 */
    @Test
    void protectsPseudonymsWithProjectScopedKeys() {
        var crypto = new PrivacyCrypto(Base64.getEncoder().encodeToString(new byte[32]));
        var operator = new PrivacyRedactionOperator(crypto);
        var input = sample("first", Map.of("prompt", "qa@example.test"));
        var encrypt = context(Map.of("strategy", "ENCRYPT"));
        var output = operator.apply(input, encrypt).getFirst();
        var marker = output.getPayload().get("prompt").toString();
        assertThat(marker).startsWith("[EMAIL:E1:").doesNotContain("qa@example.test");
        assertThat(operator.apply(output, encrypt)).containsExactly(output);
        var encoded = marker.substring("[EMAIL:E1:".length(), marker.length() - 1);
        assertThat(new String(crypto.recover("project", "EMAIL", encoded), StandardCharsets.UTF_8))
                .isEqualTo("qa@example.test");
        assertThatThrownBy(() -> crypto.recover("another", "EMAIL", encoded))
                .isInstanceOf(HubException.class);
        var hash = operator.apply(input, context(Map.of("strategy", "HASH"))).getFirst();
        assertThat(hash.getPayload().get("prompt").toString()).matches("\\[EMAIL:H1:[a-f0-9]{64}]");
    }

    /**
     * 构造固定的训练样本。
     *
     * @param id 样本标识。
     * @param payload 样本内容。
     * @return 不可变测试样本。
     */
    private DataSample sample(String id, Map<String, Object> payload) {
        return new DataSample(
                id, Modality.TEXT, DataSplit.TRAIN, List.of("source-version"), List.of(), payload);
    }

    /**
     * 构造隔离的运行上下文。
     *
     * @param config 当前算子参数。
     * @return 固定训练上下文。
     */
    private PipelineContext context(Map<String, Object> config) {
        return new PipelineContext("project", "run", "source-version", DataSplit.TRAIN, config);
    }
}
