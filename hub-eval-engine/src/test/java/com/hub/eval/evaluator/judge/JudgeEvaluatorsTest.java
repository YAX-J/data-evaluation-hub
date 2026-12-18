package com.hub.eval.evaluator.judge;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.dto.eval.RubricDefinition;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.enums.PairwiseOutcome;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

/** 通过 Mock Spring AI 模型验证消偏、结构修复与统计。 */
class JudgeEvaluatorsTest {

    /** 同位置连续获胜意味着实际候选结论冲突，归为平局。 */
    @Test
    void retriesInvalidJsonAndDiscardsPositionBias() {
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(reply("not-json"), reply(vote("LEFT")), reply(vote("LEFT")));
        var registry = mock(JudgeModelRegistry.class);
        when(registry.model("project", "fixture")).thenReturn(model);
        when(registry.options("fixture")).thenReturn(ChatOptions.builder().build());
        var rubrics = mock(RubricCatalog.class);
        when(rubrics.require("project", "answer-completeness", "1"))
                .thenReturn(new RubricDefinition("answer-completeness", "1", "Completeness", "Coverage"));
        var evaluator = new JudgeEvaluators(registry, rubrics, new ObjectMapper()).pairwiseJudge();
        var sample = new DataSample("sample", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of("prompt", "question"));
        var result = evaluator.evaluate(sample, prediction("alpha"), prediction("beta"),
                new EvaluationContext("project", "task", "suite", Map.of("judges", Map.of("fixture", 1))));
        assertThat(result.getOutcome()).isEqualTo(PairwiseOutcome.TIE);
        var inputs = ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(3)).call(inputs.capture());
        assertThat(inputs.getAllValues()).anyMatch(prompt -> prompt.getUserMessage().getText().contains("上次响应格式不合法"))
                .anyMatch(prompt -> prompt.getUserMessage().getText().contains("beta"));
    }

    /** 计入结构修复后的真实裁判消耗，并标记缺少用量的响应。 */
    @Test
    void billsJudgeRetriesSeparately() {
        var metered = new ChatResponse(List.of(new Generation(new AssistantMessage(vote("TIE")))),
                ChatResponseMetadata.builder().usage(new DefaultUsage(3, 4)).build());
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(reply("not-json"), metered);
        var registry = mock(JudgeModelRegistry.class);
        when(registry.model("project", "fixture")).thenReturn(model);
        when(registry.options("fixture")).thenReturn(ChatOptions.builder().build());
        var rubrics = mock(RubricCatalog.class);
        when(rubrics.require("project", "answer-completeness", "1"))
                .thenReturn(new RubricDefinition("answer-completeness", "1", "Completeness", "Coverage"));
        var sample = new DataSample("sample", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of("prompt", "question"));
        var judge = (JudgeEvaluators.MeteredJudge) new JudgeEvaluators(registry, rubrics, new ObjectMapper())
                .pointwiseJudge();
        var outcome = new InferenceSampleOutcome(sample, "hash", prediction("alpha"), null, 5);
        judge.evaluateMetered(sample, outcome.getPrediction(),
                new EvaluationContext("project", "task", "suite", Map.of("judges", Map.of("fixture", 1))), outcome);
        assertThat(outcome.getBilledTokens()).isEqualTo(12);
        assertThat(outcome.getJudgeTokens()).isEqualTo(7);
        assertThat(outcome.getUnmeteredJudgments()).isOne();
    }

    /** 通过黄金子集校验期望一致率修正。 */
    @Test
    void calibratesAgainstHumanLabels() {
        var left = PairwiseOutcome.LEFT_WIN;
        var right = PairwiseOutcome.RIGHT_WIN;
        assertThat(JudgeEvaluators.kappa(List.of(left, left, right, right), List.of(left, right, right, right)))
                .isCloseTo(0.5, within(1e-9));
        assertThat(JudgeEvaluators.kappa(List.of(left), List.of(left))).isNull();
    }

    /**
     * 构造测试的聊天响应。
     *
     * @param body 响应正文。
     * @return Spring AI 结果。
     */
    private ChatResponse reply(String body) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(body))));
    }

    /**
     * 固定结构化投票。
     *
     * @param winner 模拟胜者。
     * @return 评分 JSON。
     */
    private String vote(String winner) {
        return "{\"winner\":\"" + winner + "\",\"leftScore\":0.8,\"rightScore\":0.2,\"reason\":\"ok\"}";
    }

    /**
     * 创建待比较预测。
     *
     * @param text 匿名答案。
     * @return 预测。
     */
    private PredictionResult prediction(String text) {
        return new PredictionResult("sample", "fixed", Map.of("text", text), null, null, null, null, List.of());
    }

    /** 两名裁判的正反向请求必须同时在途，四次真实用量各入账一次。 */
    @Test
    void metersConcurrentPairs() {
        var entered = new CountDownLatch(4);
        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            entered.countDown();
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            return new ChatResponse(List.of(new Generation(new AssistantMessage(vote("TIE")))),
                    ChatResponseMetadata.builder().usage(new DefaultUsage(3, 4)).build());
        });
        var registry = mock(JudgeModelRegistry.class);
        for (String alias : List.of("one", "two")) {
            when(registry.model("project", alias)).thenReturn(model);
            when(registry.options(alias)).thenReturn(ChatOptions.builder().build());
        }
        var rubrics = mock(RubricCatalog.class);
        when(rubrics.require("project", "answer-completeness", "1"))
                .thenReturn(new RubricDefinition("answer-completeness", "1", "Completeness", "Coverage"));
        var judge = (JudgeEvaluators.MeteredPairwise) new JudgeEvaluators(registry, rubrics, new ObjectMapper())
                .pairwiseJudge();
        var sample = new DataSample("sample", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of("prompt", "q"));
        var outcome = new InferenceSampleOutcome(sample, "hash", prediction("alpha"), null, 0);
        judge.evaluateMetered(sample, outcome.getPrediction(), prediction("beta"),
                new EvaluationContext("project", "task", "suite", Map.of("judges", Map.of("one", 1, "two", 1))), outcome);
        assertThat(outcome.getJudgeTokens()).isEqualTo(28);
        assertThat(outcome.getBilledTokens()).isEqualTo(28);
    }

    /** 仅调整外层裁判权重或聚合模式时，单次裁判结果仍复用缓存不重复计费。 */
    @Test
    @SuppressWarnings("unchecked")
    void reusesSingleJudgeCacheAcrossAggregationWeights() {
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var store = new HashMap<String, String>();
        when(values.get(any())).thenAnswer(call -> store.get(call.getArgument(0)));
        org.mockito.Mockito.doAnswer(call -> store.put(call.getArgument(0), call.getArgument(1)))
                .when(values).set(any(), any(), any(Duration.class));
        var json = new ObjectMapper();
        var cache = new JudgeCache(redis, json);

        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(
                List.of(new Generation(new AssistantMessage(vote("TIE")))),
                ChatResponseMetadata.builder().usage(new DefaultUsage(5, 5)).build()));
        var registry = mock(JudgeModelRegistry.class);
        when(registry.model("project", "one")).thenReturn(model);
        when(registry.options("one")).thenReturn(ChatOptions.builder().build());
        when(registry.fingerprint("one")).thenReturn("fp-one");
        var rubrics = mock(RubricCatalog.class);
        when(rubrics.require("project", "answer-completeness", "1"))
                .thenReturn(new RubricDefinition("answer-completeness", "1", "Completeness", "Coverage"));

        var judge = (JudgeEvaluators.MeteredJudge) new JudgeEvaluators(registry, rubrics, json, cache)
                .pointwiseJudge();
        var sample = new DataSample("sample", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of("prompt", "q"));
        var first = new InferenceSampleOutcome(sample, "hash", prediction("alpha"), null, 0);
        var second = new InferenceSampleOutcome(sample, "hash", prediction("alpha"), null, 0);
        judge.evaluateMetered(sample, first.getPrediction(),
                new EvaluationContext("project", "t1", "s1", Map.of("judges", Map.of("one", 1))), first);
        judge.evaluateMetered(sample, second.getPrediction(),
                new EvaluationContext("project", "t2", "s2",
                        Map.of("judges", Map.of("one", 3), "aggregation", "majority")), second);

        verify(model, times(1)).call(any(Prompt.class));
        assertThat(first.getJudgeTokens()).isEqualTo(10);
        assertThat(second.getJudgeTokens()).isZero();
    }

    /** 内置 agent-task-completion 量表无需查库，且向裁判投影有界脱敏的 leftTrace 轨迹摘要。 */
    @Test
    void projectsBoundedAgentTraceWithBuiltinCompletionRubric() {
        @SuppressWarnings("unchecked")
        var provider = (org.springframework.beans.factory.ObjectProvider<
                org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate>)
                mock(org.springframework.beans.factory.ObjectProvider.class);
        var rubrics = new RubricCatalog(provider);
        var builtin = rubrics.require("project", "agent-task-completion", "1");
        assertThat(builtin.getInstructions()).contains("工具轨迹");

        var model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(
                new ChatResponse(
                        List.of(new Generation(new AssistantMessage(
                                "{\"winner\":\"TIE\",\"leftScore\":0.9,\"rightScore\":0.0,\"reason\":\"轨迹完整\"}"))),
                        ChatResponseMetadata.builder().usage(new DefaultUsage(6, 4)).build()));
        var registry = mock(JudgeModelRegistry.class);
        when(registry.model("project", "fixture")).thenReturn(model);
        when(registry.options("fixture")).thenReturn(ChatOptions.builder().build());

        var steps = new java.util.ArrayList<Map<String, Object>>();
        for (int idx = 0; idx < 18; idx++) {
            steps.add(Map.of(
                    "name", "tool_" + idx,
                    "arguments", Map.of("secretArg", "sensitive-" + idx),
                    "observation", "private_obs_" + idx));
        }
        var traced = new PredictionResult("sample", "v1", Map.of("text", "最终回复"), 10L, null, 5L, 5L, steps);
        var sample = new DataSample("sample", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(),
                Map.of("prompt", "执行多步查询"));
        var judge = new JudgeEvaluators(registry, rubrics, new ObjectMapper()).pointwiseJudge();
        var score = judge.evaluate(sample, traced, new EvaluationContext(
                "project", "task", "suite",
                Map.of("rubricId", "agent-task-completion", "judges", Map.of("fixture", 1))));
        assertThat(score.getScore()).isCloseTo(0.9, within(1e-9));

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(model).call(captor.capture());
        String promptText = captor.getValue().getUserMessage().getText();
        assertThat(promptText)
                .contains("leftTrace")
                .contains("tool_0")
                .contains("tool_15")
                .contains("truncatedSteps")
                .doesNotContain("tool_17")
                .doesNotContain("sensitive-0")
                .doesNotContain("private_obs_0");
    }
}
