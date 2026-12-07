package com.hub.pipeline.operator.synthetic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

/** 验证模型边界、结构化响应、血缘和实际累计用量。 */
class SyntheticOperatorTest {

    /** 模拟部署模型，无网络调用。 */
    private final ChatModel chat = mock(ChatModel.class);

    /** 模拟任务预算记录。 */
    private final ModelCallMeter meter = mock(ModelCallMeter.class);

    /** 项目专用模型路由。 */
    private final SpringAiSyntheticModels models =
            new SpringAiSyntheticModels(
                    List.of(
                            new SyntheticModelBinding(
                                    "local-test", "local", Set.of("project"), chat, 500, 200)));

    /** JSON 错误最多重试一次，失败响应曾消耗的用量也必须记账。 */
    @Test
    void retriesInvalidJsonAndMetersBothResponses() {
        when(chat.call(any(Prompt.class)))
                .thenReturn(
                        response("not json", 9, 4),
                        response(
                                """
                                    ```json
                                    {\"items\":[{\"prompt\":\"Please adapt the example to a new context.\"}]}
                                    ```
                                    \
                                    """,
                                12,
                                8));
        var original = seed(DataSplit.TRAIN, Map.of("prompt", "Rewrite a simple sentence"));
        var output =
                new EvolInstructOperator(models)
                        .apply(original, context(DataSplit.TRAIN, Map.of()), meter);
        assertThat(output).hasSize(1);
        assertThat(output.getFirst().getSplit()).isEqualTo(DataSplit.TRAIN);
        assertThat(output.getFirst().getSampleId())
                .startsWith("syn-")
                .isNotEqualTo(original.getSampleId());
        assertThat(output.getFirst().getTags())
                .contains("synthetic=true", "seedSampleId=seed", "generatorModel=local-test");
        assertThat(output.getFirst().getSourceLineage()).containsExactly("parent", "version");
        var checks = inOrder(meter, chat);
        checks.verify(meter).begin(anyLong());
        checks.verify(chat).call(any(Prompt.class));
        checks.verify(meter).complete(13L);
        checks.verify(meter).begin(anyLong());
        checks.verify(chat).call(any(Prompt.class));
        checks.verify(meter).complete(20L);
    }

    /** 输出契约缺失字段时拒绝模型结果，禁止模型伪造平台来源标签。 */
    @Test
    void rejectsGeneratedRowsMissingTargetContract() {
        var contract =
                Map.of(
                        "name",
                        "required-reference",
                        "version",
                        "1",
                        "fieldMappings",
                        List.of(
                                Map.of(
                                        "sourcePath",
                                        "/reference",
                                        "targetField",
                                        "reference",
                                        "required",
                                        true)));
        when(chat.call(any(Prompt.class)))
                .thenReturn(response("{\"items\":[{\"prompt\":\"A new instruction\"}]}", 6, 3))
                .thenReturn(
                        response(
                                "{\"items\":[{\"prompt\":\"Answer\",\"synthetic\":false}]}", 8, 4));
        assertThatThrownBy(
                        () ->
                                new EvolInstructOperator(models)
                                        .apply(
                                                seed(
                                                        DataSplit.TRAIN,
                                                        Map.of("prompt", "seed prompt")),
                                                context(
                                                        DataSplit.TRAIN,
                                                        Map.of("outputContract", contract)),
                                                meter))
                .isInstanceOf(HubException.class)
                .hasMessage("PIPELINE_MODEL_OUTPUT_INVALID");
    }

    /** 多跳问答保留两个不同切片的原文作为上下文。 */
    @Test
    void preservesSourceTextForMultiHopQuestions() {
        var chunks =
                List.of(
                        "Alpha is stored in the first office.",
                        "Beta is stored in the second office.");
        var config = context(DataSplit.EVAL, Map.of("hops", 2));
        when(chat.call(any(Prompt.class)))
                .thenReturn(
                        response(
                                """
                                    {\"prompt\":\"Where are Alpha and Beta stored?\",
                                    \"reference\":\"They are in the first and second offices.\"}
                                    \
                                    """,
                                19,
                                22));
        var output =
                new RagQaOperator(models)
                        .apply(seed(DataSplit.EVAL, Map.of("context", chunks)), config, meter);
        assertThat(output.getFirst().getPayload())
                .containsEntry("context", String.join("\n", chunks));
    }

    /** 低置信仅提供候选标签，高置信可保留正式字段，并保存原输入内容。 */
    @Test
    void routesConfidenceWithoutDroppingOriginalMetadata() {
        when(chat.call(any(Prompt.class)))
                .thenReturn(
                        response("{\"items\":[{\"label\":\"billing\",\"confidence\":50}]}", 10, 12),
                        response(
                                "{\"items\":[{\"label\":\"billing\",\"confidence\":90}]}", 10, 12));
        var input =
                seed(DataSplit.TRAIN, Map.of("prompt", "I need the invoice.", "custom", "kept"));
        var config = context(DataSplit.TRAIN, Map.of("labels", List.of("billing", "support")));
        var operator = new AiAnnotationOperator(models);
        var low = operator.apply(input, config, meter).getFirst();
        var high = operator.apply(input, config, meter).getFirst();
        assertThat(low.getPayload())
                .containsEntry("suggestedLabel", "billing")
                .containsEntry("custom", "kept")
                .doesNotContainKey("label");
        assertThat(low.getTags()).contains("annotationStatus=NEEDS_REVIEW");
        assertThat(high.getPayload()).containsEntry("label", "billing");
        assertThat(high.getTags()).contains("annotationStatus=ACCEPTED");
    }

    /** GOLD 输入和不匹配凭证别名均在调用模型前拒绝。 */
    @Test
    void rejectsUnauthorizedInputsWithoutModelCalls() {
        var operator = new BadcaseSynthesisOperator(models);
        assertThatThrownBy(
                        () ->
                                operator.apply(
                                        seed(DataSplit.GOLD, Map.of("prompt", "test")),
                                        context(DataSplit.GOLD, Map.of()),
                                        meter))
                .isInstanceOf(HubException.class);
        assertThatThrownBy(
                        () ->
                                operator.apply(
                                        seed(DataSplit.TRAIN, Map.of("prompt", "test")),
                                        context(
                                                DataSplit.TRAIN,
                                                Map.of("credentialRef", "foreign")),
                                        meter))
                .isInstanceOf(HubException.class);
        verifyNoInteractions(chat, meter);
    }

    /**
     * 构造受控本地项目调用上下文。
     *
     * @param split 固定分区。
     * @param additional 用例附加配置。
     * @return 冻结运行上下文。
     */
    private PipelineContext context(DataSplit split, Map<String, Object> additional) {
        var config = new LinkedHashMap<String, Object>();
        config.put("modelRef", "local-test");
        config.put("credentialRef", "local");
        config.putAll(additional);

        return new PipelineContext("project", "run", "version", split, config, "node");
    }

    /**
     * 构造带源血缘的固定种子。
     *
     * @param split 数据分区。
     * @param payload 测试载荷。
     * @return 不可变样本。
     */
    private DataSample seed(DataSplit split, Map<String, Object> payload) {
        return new DataSample("seed", Modality.TEXT, split, List.of("parent"), List.of(), payload);
    }

    /**
     * 创建带显式计数的模型响应。
     *
     * @param text 模型正文。
     * @param input 已消耗的输入 Token。
     * @param output 已生成的输出 Token。
     * @return 标准 Spring AI 响应。
     */
    private ChatResponse response(
            String text,
            int input,
            int output) {
        return new ChatResponse(
                List.of(new Generation(new AssistantMessage(text))),
                ChatResponseMetadata.builder().usage(new DefaultUsage(input, output)).build());
    }
}
