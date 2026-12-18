package com.hub.eval.sut;

import com.hub.core.enums.SutCapability;
import java.util.Set;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.io.ByteStreams;
import com.google.common.io.CountingInputStream;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/** 通过 Spring AI ChatModel 契约执行 OpenAI 兼容对话，用实际流式内容测量首 Token 和生成速度。 */
@Component
@RequiredArgsConstructor
public class OpenAiCompatibleSutAdapter extends AbstractSutAdapter {

    /** 受控 HTTP 传输。 */
    private final SutHttpTransport transport;

    /** SSE 数据帧使用的 JSON 映射。 */
    private final ObjectMapper json;

    /** {@inheritDoc} */
    @Override
    public String type() {
        return "openai-compatible";
    }

    /**
     * 创建共享受控传输的 Spring AI 模型。
     *
     * @param config 固定裁判端点。
     * @param credential 延迟凭证。
     * @return Spring AI 聊天模型。
     */
    public ChatModel chatModel(SutConfig config, Supplier<byte[]> credential) {
        return new CompatibleChatModel(config, credential);
    }

    /** {@inheritDoc} */
    @Override
    Map<String, Object> configProperties() {
        return Map.of("model", Map.of("type", "string"), "maxTokens", Map.of("type", "integer"),
                "temperature", Map.of("type", "number"), "stream", Map.of("type", "boolean"));
    }

    /** {@inheritDoc} */
    @Override
    void validate(Map<String, Object> parameters) {
        super.validate(parameters);
        Object max = parameters.getOrDefault("maxTokens", 1024);
        Object temperature = parameters.getOrDefault("temperature", 0);
        if (text(parameters, "model") == null
                || !(max instanceof Number maxNumber) || maxNumber.doubleValue() != maxNumber.intValue()
                || maxNumber.intValue() < 1 || maxNumber.intValue() > 32768
                || !(temperature instanceof Number temp) || !Double.isFinite(temp.doubleValue())
                || temp.doubleValue() < 0 || temp.doubleValue() > 2
                || !(parameters.getOrDefault("stream", true) instanceof Boolean)) {
            throw invalid();
        }
    }

    /** {@inheritDoc} */
    @Override
    public PredictionResult predict(DataSample sample, SutConfig config, Supplier<byte[]> credential) {
        var parameters = config.getParameters();
        var options = ChatOptions.builder()
                .model(text(parameters, "model"))
                .maxTokens(((Number) parameters.getOrDefault("maxTokens", 1024)).intValue())
                .temperature(((Number) parameters.getOrDefault("temperature", 0)).doubleValue())
                .build();
        var prompt = new Prompt(messages(sample), options);
        boolean streaming = !Boolean.FALSE.equals(parameters.get("stream"));
        long started = System.nanoTime();

        return SutCalls.retry(() -> {
            var model = new CompatibleChatModel(config, credential);
            var measurement = new StreamMeasurement(started);
            if (streaming) {
                model.stream(prompt).doOnNext(measurement::record).blockLast();
            } else {
                measurement.record(model.call(prompt));
            }
            if (measurement.answer.isEmpty()) {
                throw SutCalls.failure("SUT_INVALID_RESPONSE");
            }

            Long ttft = streaming ? measurement.first : null;
            Double tpot = null;
            if (ttft != null && measurement.outputTokens != null && measurement.outputTokens > 1) {
                tpot = (double) (measurement.last - ttft) / (measurement.outputTokens - 1);
            }
            return PredictionResult.builder()
                    .sampleId(sample.getSampleId())
                    .sutVersion(config.getSutVersion())
                    .output(Map.of("text", measurement.answer.toString()))
                    .trace(List.of())
                    .latencyMs(elapsed(started))
                    .ttftMs(ttft)
                    .tpotMs(tpot)
                    .inputTokens(measurement.inputTokens)
                    .outputTokens(measurement.outputTokens)
                    .build();
        });
    }

    /**
     * 构造 Spring AI 单轮或多轮文本消息。
     *
     * @param sample 待推理样本。
     * @return 顺序固定的消息。
     */
    private List<Message> messages(DataSample sample) {
        if (sample.getPayload().get("messages") instanceof List<?> messages && !messages.isEmpty()) {
            List<Message> result = new ArrayList<>();
            for (Object value : messages) {
                if (!(value instanceof Map<?, ?> message) || !(message.get("content") instanceof String content)
                        || !(message.get("role") instanceof String role)) {
                    throw SutCalls.failure("SUT_INVALID_INPUT");
                }
                result.add(switch (role) {
                    case "system" -> new SystemMessage(content);
                    case "assistant" -> new AssistantMessage(content);
                    case "user" -> new UserMessage(content);
                    default -> throw SutCalls.failure("SUT_INVALID_INPUT");
                });
            }
            return result;
        }
        Object input = sample.getPayload().get("prompt");
        if (!(input instanceof String text) || text.isBlank()) {
            throw SutCalls.failure("SUT_INVALID_INPUT");
        }
        return List.of(new UserMessage(text));
    }

    /** 只在一次调用中持有配置和延迟取密能力。 */
    @RequiredArgsConstructor
    private final class CompatibleChatModel implements ChatModel {

        /** 已登记调用配置。 */
        private final SutConfig config;

        /** 实际发起调用时的临时凭证。 */
        private final Supplier<byte[]> credential;

        /** {@inheritDoc} */
        @Override
        public ChatResponse call(Prompt prompt) {
            return transport.exchange(config, body(prompt, false), "application/json", credential, (input, secret) -> {
                byte[] bytes = input.readNBytes(SutHttpTransport.MAX_BYTES + 1);
                if (bytes.length > SutHttpTransport.MAX_BYTES) {
                    throw SutCalls.failure("SUT_RESPONSE_TOO_LARGE");
                }
                var node = json.readTree(bytes);
                SutHttpTransport.rejectEcho(node.toString(), secret);
                return unpack(node, "message");
            });
        }

        /** {@inheritDoc} */
        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            return Flux.create(sink -> {
                transport.exchange(config, body(prompt, true), "text/event-stream", credential, (input, secret) -> {
                    frames(input, secret, sink::next);
                    return null;
                });
                sink.complete();
            });
        }

        /**
         * 准备兼容服务请求体。
         *
         * @param prompt Spring AI 对话。
         * @param stream 是否要求流式传输。
         * @return 请求体。
         */
        private Map<String, Object> body(Prompt prompt, boolean stream) {
            var options = prompt.getOptions();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("model", options.getModel());
            result.put("max_tokens", options.getMaxTokens());
            result.put("temperature", options.getTemperature());
            result.put("messages", prompt.getInstructions().stream()
                    .map(message -> Map.of("role", message.getMessageType().getValue(), "content", message.getText()))
                    .toList());
            result.put("stream", stream);
            if (stream) {
                result.put("stream_options", Map.of("include_usage", true));
            }
            return result;
        }

        /**
         * 逐个读取有界 SSE 事件，记录 usage-only 帧并要求完整结束标记。
         *
         * @param input 下游响应流。
         * @param secret 当前凭证。
         * @param emit 逐帧发送到 Spring AI。
         * @throws IOException 流读取或 JSON 解析失败。
         */
        private void frames(InputStream input, byte[] secret, Consumer<ChatResponse> emit) throws IOException {
            var bounded = new CountingInputStream(ByteStreams.limit(input, SutHttpTransport.MAX_BYTES + 1L));
            var reader = new BufferedReader(new InputStreamReader(bounded, StandardCharsets.UTF_8));
            var event = new StringBuilder();
            var answer = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (bounded.getCount() > SutHttpTransport.MAX_BYTES) {
                    throw SutCalls.failure("SUT_RESPONSE_TOO_LARGE");
                }
                if (line.startsWith("data:")) {
                    event.append(line.substring(5).stripLeading()).append('\n');
                } else if (line.isEmpty() && !event.isEmpty()) {
                    String payload = event.toString().strip();
                    if (payload.equals("[DONE]")) {
                        SutHttpTransport.rejectEcho(answer.toString(), secret);
                        return;
                    }
                    var node = json.readTree(payload);
                    SutHttpTransport.rejectEcho(node.toString(), secret);
                    var frame = unpack(node, "delta");
                    if (frame.getResult() != null) {
                        answer.append(frame.getResult().getOutput().getText());
                    }
                    emit.accept(frame);
                    event.setLength(0);
                }
            }
            if (event.toString().strip().equals("[DONE]")) {
                SutHttpTransport.rejectEcho(answer.toString(), secret);
                return;
            }
            throw SutCalls.failure("SUT_STREAM_INCOMPLETE");
        }

        /**
         * 将兼容服务帧映射成标准 Spring AI 对象。
         *
         * @param node 兼容服务响应。
         * @param field 内容字段。
         * @return Spring AI 消息和用量。
         */
        private ChatResponse unpack(JsonNode node, String field) {
            if (node.has("error") || !node.path("choices").isArray()) {
                throw SutCalls.failure("SUT_INVALID_RESPONSE");
            }
            var usage = node.path("usage");
            var metadata = ChatResponseMetadata.builder();
            if (usage.path("prompt_tokens").canConvertToInt() && usage.path("completion_tokens").canConvertToInt()) {
                int inputTokens = usage.get("prompt_tokens").asInt();
                int outputTokens = usage.get("completion_tokens").asInt();
                if (inputTokens < 0 || outputTokens < 0) {
                    throw SutCalls.failure("SUT_INVALID_RESPONSE");
                }
                metadata.usage(new DefaultUsage(inputTokens, outputTokens));
            }
            var content = node.path("choices").path(0).path(field).path("content");
            var result = content.isTextual()
                    ? List.of(new Generation(new AssistantMessage(content.asText()))) : List.<Generation>of();
            return new ChatResponse(result, metadata.build());
        }
    }

    /** 累计实际文本帧时间及供应商汇总 Token。 */
    @RequiredArgsConstructor
    private static final class StreamMeasurement {

        /** 请求开始时刻。 */
        private final long started;

        /** 合并后的文本内容。 */
        private final StringBuilder answer = new StringBuilder();

        /** 第一个有文本帧的延迟。 */
        private Long first;

        /** 最后一个有文本帧的延迟。 */
        private long last;

        /** 提供方报告的输入 Token。 */
        private Long inputTokens;

        /** 提供方报告的输出 Token。 */
        private Long outputTokens;

        /**
         * 记录实际文本时间，角色帧和末尾用量帧不参与。
         *
         * @param frame 当前标准响应。
         */
        private void record(ChatResponse frame) {
            if (frame.getResult() != null) {
                String text = frame.getResult().getOutput().getText();
                if (text != null && !text.isEmpty()) {
                    last = elapsed(started);
                    if (first == null) {
                        first = last;
                    }
                    answer.append(text);
                }
            }
            var usage = frame.getMetadata().getUsage();
            if (usage instanceof DefaultUsage) {
                inputTokens = usage.getPromptTokens().longValue();
                outputTokens = usage.getCompletionTokens().longValue();
            }
        }
    }

    /** {@inheritDoc} */
    @Override
    Set<SutCapability> capabilities() {
        return Set.of(SutCapability.GENERATE, SutCapability.STREAM);
    }
}
