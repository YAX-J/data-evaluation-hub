package com.hub.eval.sut;

import com.hub.core.enums.SutCapability;
import java.util.Set;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 将 Agent 工具调用和 RAG 检索上下文映射为标准预测。 */
@Component
@RequiredArgsConstructor
public class AgentTraceSutAdapter extends AbstractSutAdapter {

    /** 通用 HTTP 调用适配器。 */
    private final HttpRestSutAdapter rest;

    /** {@inheritDoc} */
    @Override
    public String type() {
        return "agent-trace";
    }

    /** {@inheritDoc} */
    @Override
    Map<String, Object> configProperties() {
        return LimitedJsonPath.MAPPING_SCHEMA;
    }

    /** {@inheritDoc} */
    @Override
    void validate(Map<String, Object> config) {
        super.validate(config);
        validateMapping(config);
    }

    /** {@inheritDoc} */
    @Override
    public PredictionResult predict(DataSample sample, SutConfig config, Supplier<byte[]> credential) {
        long started = System.nanoTime();
        var response = rest.invoke(sample, config, credential);
        var output = new LinkedHashMap<>(LimitedJsonPath.object(
                response, text(config.getParameters(), "responsePath")));
        var trace = new ArrayList<Map<String, Object>>();
        append(trace, response.getOrDefault("trace", output.remove("trace")));
        append(trace, response.getOrDefault("tool_calls", output.remove("tool_calls")));

        Object contexts = response.getOrDefault("retrieved_contexts", output.get("retrieved_contexts"));
        if (contexts != null && !(contexts instanceof List<?>)) {
            throw SutCalls.failure("SUT_INVALID_RESPONSE");
        }
        if (contexts != null) {
            output.put("retrieved_contexts", contexts);
        }

        return PredictionResult.builder()
                .sampleId(sample.getSampleId())
                .sutVersion(config.getSutVersion())
                .output(output)
                .latencyMs(elapsed(started))
                .trace(trace)
                .build();
    }

    /**
     * 追加结构化工具步骤并拒绝不合契约的响应。
     *
     * @param target 合并的规范轨迹。
     * @param source 上游轨迹。
     */
    private void append(List<Map<String, Object>> target, Object source) {
        if (source == null) {
            return;
        }
        if (!(source instanceof List<?> values)) {
            throw SutCalls.failure("SUT_INVALID_RESPONSE");
        }
        for (Object value : values) {
            if (!(value instanceof Map<?, ?> entry)) {
                throw SutCalls.failure("SUT_INVALID_RESPONSE");
            }
            @SuppressWarnings("unchecked")
            var event = (Map<String, Object>) entry;
            target.add(event);
        }
    }

    /** {@inheritDoc} */
    @Override
    Set<SutCapability> capabilities() {
        return Set.of(SutCapability.GENERATE, SutCapability.TOOL_CALL);
    }
}
