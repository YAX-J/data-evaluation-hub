package com.hub.eval.sut;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.io.ByteStreams;
import com.google.common.io.CountingInputStream;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.SutCapability;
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
import java.util.Set;
import java.util.TreeMap;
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

/**
 * 通过 Spring AI ChatModel 契约执行 OpenAI 兼容对话，支持流式首字测速、工具调用与推理模型思考链提取。
 */
@Component
@RequiredArgsConstructor
public class OpenAiCompatibleSutAdapter extends AbstractSutAdapter {

    /** 思考过程最大允许字符数。 */
    private static final int MAX_REASONING_CHARS = 65536;

    /** 单次响应最大工具调用条数。 */
    private static final int MAX_TOOL_CALLS = 64;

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
        return new CompatibleChatModel(config, credential, null, null);
    }

    /** {@inheritDoc} */
    @Override
    Map<String, Object> configProperties() {
        return Map.of(
                "model", Map.of("type", "string"),
                "maxTokens", Map.of("type", "integer"),
                "temperature", Map.of("type", "number"),
                "stream", Map.of("type", "boolean"),
                "responseFormat", Map.of("type", "string", "enum", List.of("text", "json_object", "json_schema")),
                "responseSchema", Map.of("type", "object"),
                "tools", Map.of("type", "array", "maxItems", MAX_TOOL_CALLS));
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
        String formatName = null;
        if (parameters.containsKey("responseFormat")) {
            Object format = parameters.get("responseFormat");
            if (!(format instanceof String candidate)
                    || !Set.of("text", "json_object", "json_schema").contains(candidate)) {
                throw invalid();
            }
            formatName = candidate;
        }
        if ("json_schema".equals(formatName)) {
            validateResponseSchema(parameters.get("responseSchema"));
        } else if (parameters.containsKey("responseSchema")) {
            throw invalid();
        }
        if (parameters.containsKey("tools")) {
            validateToolsSpec(parameters.get("tools"));
        }
    }

    /**
     * 校验 json_schema 模式所需的结构化 Schema 定义与体积上界。
     *
     * @param rawSchema 结构化输出 Schema。
     */
    private void validateResponseSchema(Object rawSchema) {
        if (!(rawSchema instanceof Map<?, ?> schemaMap)
                || !(schemaMap.get("name") instanceof String schemaName)
                || !schemaName.matches("[A-Za-z0-9_-]{1,64}")
                || !(schemaMap.get("schema") instanceof Map<?, ?> definition)
                || definition.isEmpty()) {
            throw invalid();
        }
        try {
            if (json.writeValueAsString(schemaMap).length() > 32768) {
                throw invalid();
            }
        } catch (JsonProcessingException exception) {
            throw invalid();
        }
    }

    /**
     * 校验工具定义列表的结构与有界体积。
     *
     * @param rawTools 工具定义列表。
     */
    private void validateToolsSpec(Object rawTools) {
        if (!(rawTools instanceof List<?> items) || items.isEmpty() || items.size() > MAX_TOOL_CALLS) {
            throw invalid();
        }
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> toolMap) || toolMap.isEmpty()) {
                throw invalid();
            }
        }
        try {
            if (json.writeValueAsString(items).length() > 65536) {
                throw invalid();
            }
        } catch (JsonProcessingException exception) {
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
        List<?> sampleTools = sample.getPayload().get("tools") instanceof List<?> list && !list.isEmpty()
                ? list : null;
        long started = System.nanoTime();

        return SutCalls.retry(() -> {
            var measurement = new StreamMeasurement(started);
            var model = new CompatibleChatModel(config, credential, measurement, sampleTools);
            if (streaming) {
                model.stream(prompt).doOnNext(measurement::record).blockLast();
            } else {
                measurement.record(model.call(prompt));
            }
            List<Map<String, Object>> trace = measurement.buildTrace();
            if (measurement.answer.isEmpty() && trace.isEmpty()) {
                throw SutCalls.failure("SUT_INVALID_RESPONSE");
            }

            Long ttft = streaming ? measurement.first : null;
            Double tpot = null;
            if (ttft != null && measurement.outputTokens != null && measurement.outputTokens > 1) {
                tpot = (double) (measurement.last - ttft) / (measurement.outputTokens - 1);
            }

            var output = new LinkedHashMap<String, Object>();
            output.put("text", measurement.answer.toString());
            if (!measurement.reasoning.isEmpty()) {
                output.put("reasoning", measurement.reasoning.toString());
            }
            if (measurement.reasoningTokens != null) {
                output.put("reasoningTokens", measurement.reasoningTokens);
                if (measurement.outputTokens != null) {
                    output.put("answerTokens", Math.max(0L, measurement.outputTokens - measurement.reasoningTokens));
                }
            }
            if (!trace.isEmpty()) {
                output.put("tool_calls", trace);
            }

            return PredictionResult.builder()
                    .sampleId(sample.getSampleId())
                    .sutVersion(config.getSutVersion())
                    .output(Map.copyOf(output))
                    .trace(trace)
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

    /** 只在一次调用中持有配置、延迟取密与扩展协议帧观测。 */
    @RequiredArgsConstructor
    private final class CompatibleChatModel implements ChatModel {

        /** 已登记调用配置。 */
        private final SutConfig config;

        /** 实际发起调用时的临时凭证。 */
        private final Supplier<byte[]> credential;

        /** 可选的思考链与工具调用收集器。 */
        private final StreamMeasurement observation;

        /** 样本级可选工具列表。 */
        private final List<?> sampleTools;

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
         * 准备兼容服务请求体，仅在显式配置时附加 response_format 与 tools。
         *
         * @param prompt Spring AI 对话。
         * @param stream 是否要求流式传输。
         * @return 请求体。
         */
        private Map<String, Object> body(Prompt prompt, boolean stream) {
            var options = prompt.getOptions();
            var params = config.getParameters();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("model", options.getModel());
            result.put("max_tokens", options.getMaxTokens());
            result.put("temperature", options.getTemperature());
            result.put("messages", prompt.getInstructions().stream()
                    .map(message -> Map.of("role", message.getMessageType().getValue(), "content", message.getText()))
                    .toList());
            if (params.get("responseFormat") instanceof String format) {
                if ("json_object".equals(format)) {
                    result.put("response_format", Map.of("type", "json_object"));
                } else if ("json_schema".equals(format) && params.get("responseSchema") instanceof Map<?, ?> schema) {
                    result.put("response_format", Map.of("type", "json_schema", "json_schema", schema));
                }
            }
            Object tools = params.get("tools") != null ? params.get("tools") : sampleTools;
            if (tools instanceof List<?> list && !list.isEmpty()) {
                result.put("tools", list);
            }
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
         * 将兼容服务帧映射成标准 Spring AI 对象，并同步采集思考链与增量工具调用。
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
                var reasoningTokens = usage.path("completion_tokens_details").path("reasoning_tokens");
                if (observation != null && reasoningTokens.canConvertToLong() && reasoningTokens.asLong() >= 0) {
                    observation.reasoningTokens = reasoningTokens.asLong();
                }
            }
            var choicePayload = node.path("choices").path(0).path(field);
            if (observation != null && choicePayload.isObject()) {
                var reasoning = choicePayload.path("reasoning_content");
                if (!reasoning.isTextual()) {
                    reasoning = choicePayload.path("reasoning");
                }
                if (reasoning.isTextual() && !reasoning.asText().isEmpty()) {
                    observation.recordReasoning(reasoning.asText());
                }
                var toolCalls = choicePayload.path("tool_calls");
                if (toolCalls.isArray()) {
                    observation.recordToolCalls(toolCalls, "delta".equals(field));
                }
            }
            var content = choicePayload.path("content");
            var result = content.isTextual()
                    ? List.of(new Generation(new AssistantMessage(content.asText()))) : List.<Generation>of();
            return new ChatResponse(result, metadata.build());
        }
    }

    /** 累计实际文本帧时间、思考过程、增量工具调用及供应商汇总 Token。 */
    @RequiredArgsConstructor
    private static final class StreamMeasurement {

        /** 请求开始时刻。 */
        private final long started;

        /** 合并后的文本内容。 */
        private final StringBuilder answer = new StringBuilder();

        /** 合并后的推理模型思考链内容。 */
        private final StringBuilder reasoning = new StringBuilder();

        /** 按槽位排序累积的工具调用帧。 */
        private final Map<Integer, ToolCallBuffer> toolCalls = new TreeMap<>();

        /** 第一个有文本或思考帧的延迟。 */
        private Long first;

        /** 最后一个有生成帧的延迟。 */
        private long last;

        /** 提供方报告的输入 Token。 */
        private Long inputTokens;

        /** 提供方报告的输出 Token。 */
        private Long outputTokens;

        /** 提供方报告的思考 Token。 */
        private Long reasoningTokens;

        /**
         * 记录实际文本时间，角色帧和末尾用量帧不参与。
         *
         * @param frame 当前标准响应。
         */
        private void record(ChatResponse frame) {
            if (frame.getResult() != null) {
                String text = frame.getResult().getOutput().getText();
                if (text != null && !text.isEmpty()) {
                    markProgress();
                    answer.append(text);
                }
            }
            var usage = frame.getMetadata().getUsage();
            if (usage instanceof DefaultUsage) {
                inputTokens = usage.getPromptTokens().longValue();
                outputTokens = usage.getCompletionTokens().longValue();
            }
        }

        /**
         * 累积推理模型思考内容并计入首字与生成时长。
         *
         * @param chunk 思考增量文本。
         */
        private void recordReasoning(String chunk) {
            if (reasoning.length() + chunk.length() > MAX_REASONING_CHARS) {
                throw SutCalls.failure("SUT_RESPONSE_TOO_LARGE");
            }
            markProgress();
            reasoning.append(chunk);
        }

        /**
         * 累积非流式或流式工具调用帧。
         *
         * @param array tool_calls JSON 数组。
         * @param incremental 是否按 index 增量拼接。
         */
        private void recordToolCalls(JsonNode array, boolean incremental) {
            int fallbackIndex = 0;
            for (JsonNode item : array) {
                if (!item.isObject()) {
                    throw SutCalls.failure("SUT_INVALID_RESPONSE");
                }
                int slot = incremental && item.path("index").canConvertToInt()
                        ? item.get("index").asInt() : fallbackIndex++;
                if (slot < 0 || slot >= MAX_TOOL_CALLS) {
                    throw SutCalls.failure("SUT_INVALID_RESPONSE");
                }
                markProgress();
                ToolCallBuffer buffer = toolCalls.computeIfAbsent(slot, ignored -> new ToolCallBuffer());
                if (item.path("id").isTextual()) {
                    buffer.id = item.get("id").asText();
                }
                JsonNode fn = item.path("function");
                if (fn.path("name").isTextual()) {
                    buffer.name.append(fn.get("name").asText());
                }
                if (fn.path("arguments").isTextual()) {
                    String part = fn.get("arguments").asText();
                    if (buffer.arguments.length() + part.length() > 32768) {
                        throw SutCalls.failure("SUT_RESPONSE_TOO_LARGE");
                    }
                    buffer.arguments.append(part);
                }
            }
        }

        /**
         * 构建供 AgentMetrics 与报告消费的标准化轨迹列表。
         *
         * @return 不可变工具轨迹列表。
         */
        private List<Map<String, Object>> buildTrace() {
            if (toolCalls.isEmpty()) {
                return List.of();
            }
            var result = new ArrayList<Map<String, Object>>(toolCalls.size());
            int seq = 1;
            for (ToolCallBuffer buffer : toolCalls.values()) {
                String name = buffer.name.toString().strip();
                if (name.isEmpty()) {
                    throw SutCalls.failure("SUT_INVALID_RESPONSE");
                }
                String argsText = buffer.arguments.toString();
                String callId = buffer.id == null || buffer.id.isBlank() ? "call-" + seq : buffer.id;
                seq++;
                var step = new LinkedHashMap<String, Object>();
                step.put("id", callId);
                step.put("type", "function");
                step.put("name", name);
                step.put("arguments", argsText);
                step.put("function", Map.of("name", name, "arguments", argsText));
                result.add(Map.copyOf(step));
            }
            return List.copyOf(result);
        }

        /** 记录首个与最近有效生成帧时刻。 */
        private void markProgress() {
            last = elapsed(started);
            if (first == null) {
                first = last;
            }
        }
    }

    /** 单个工具调用槽位的流式拼接缓冲。 */
    private static final class ToolCallBuffer {

        /** 工具调用标识。 */
        private String id;

        /** 函数名缓冲。 */
        private final StringBuilder name = new StringBuilder();

        /** 参数 JSON 文本缓冲。 */
        private final StringBuilder arguments = new StringBuilder();
    }

    /** {@inheritDoc} */
    @Override
    Set<SutCapability> capabilities() {
        return Set.of(
                SutCapability.GENERATE,
                SutCapability.STREAM,
                SutCapability.TOOL_CALL,
                SutCapability.STRUCTURED);
    }
}
