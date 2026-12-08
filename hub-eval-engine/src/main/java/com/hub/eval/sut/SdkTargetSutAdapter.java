package com.hub.eval.sut;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.LocalSutResult;
import com.hub.core.vo.sut.PredictionResult;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 通过既有安全 HTTP 传输调用 Starter 暴露的临时被测端点。 */
@Component
@RequiredArgsConstructor
public class SdkTargetSutAdapter extends AbstractSutAdapter {

    /** 复用目标访问、凭证、请求重试与响应大小约束。 */
    private final HttpRestSutAdapter rest;

    /** 本地目标接口的类型化解码器。 */
    private final ObjectMapper json;

    /** {@inheritDoc} */
    @Override
    public String type() {
        return "sdk-target";
    }

    /** {@inheritDoc} */
    @Override
    Map<String, Object> configProperties() {
        return Map.of("requestPath", LimitedJsonPath.MAPPING_SCHEMA.get("requestPath"),
                "requestTemplate", LimitedJsonPath.MAPPING_SCHEMA.get("requestTemplate"));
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
        try {
            var result = json.convertValue(response, LocalSutResult.class);
            if (result.getOutput() == null) {
                throw SutCalls.failure("SUT_INVALID_RESPONSE");
            }
            return PredictionResult.builder()
                    .sampleId(sample.getSampleId())
                    .sutVersion(config.getSutVersion())
                    .output(result.getOutput())
                    .trace(result.getTrace() == null ? List.of() : result.getTrace())
                    .latencyMs(elapsed(started))
                    .ttftMs(result.getTtftMs())
                    .tpotMs(result.getTpotMs())
                    .inputTokens(result.getInputTokens())
                    .outputTokens(result.getOutputTokens())
                    .build();
        } catch (IllegalArgumentException | HubException exception) {
            throw SutCalls.failure("SUT_INVALID_RESPONSE");
        }
    }
}
