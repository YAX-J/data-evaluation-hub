package com.hub.eval.sut;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.eval.sut.SutHttpTransport.AuthorizationFormat;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 通用 REST 对象请求和 JSONPath 响应适配器。 */
@Component
@RequiredArgsConstructor
public class HttpRestSutAdapter extends AbstractSutAdapter {

    /** JSON 结构类型。 */
    static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};

    /** 连接工厂。 */
    private final SutHttpTransport transport;

    /** JSON 编解码器。 */
    private final ObjectMapper json;

    /** {@inheritDoc} */
    @Override
    public String type() {
        return "http-rest";
    }

    /** {@inheritDoc} */
    @Override
    Map<String, Object> configProperties() {
        var properties = new LinkedHashMap<>(LimitedJsonPath.MAPPING_SCHEMA);
        properties.put("usageMapping", RestUsageMapping.SCHEMA);
        properties.put("responseIdField", Map.of("type", "string", "pattern", "^[A-Za-z_][A-Za-z0-9_-]{0,127}$"));
        properties.put("authorizationMode", Map.of(
                "type", "string", "enum", List.of("BEARER", "RAW"), "default", "BEARER"));
        return Map.copyOf(properties);
    }

    /** {@inheritDoc} */
    @Override
    void validate(Map<String, Object> config) {
        super.validate(config);
        validateMapping(config);
        RestUsageMapping.validate(config);
        String field = text(config, "responseIdField");
        if (field != null && (!field.matches("[A-Za-z_][A-Za-z0-9_-]{0,127}")
                || !config.containsKey("responsePath") || config.containsKey("usageMapping"))) {
            throw invalid();
        }
        authorizationFormat(config);
    }

    /** {@inheritDoc} */
    @Override
    public PredictionResult predict(DataSample sample, SutConfig config, Supplier<byte[]> credential) {
        long started = System.nanoTime();
        var response = invoke(sample, config, credential, authorizationFormat(config.getParameters()));
        var output = LimitedJsonPath.object(response, text(config.getParameters(), "responsePath"));
        String field = text(config.getParameters(), "responseIdField");
        if (field != null) {
            // 在缓存和分析写入前丢弃搜索结果中的作者、摘要等无关字段。
            if (!(output.get("value") instanceof List<?> documents)) {
                throw SutCalls.failure("SUT_INVALID_RESPONSE");
            }
            output = Map.of("value", documents.stream().map(item -> extractId(item, field)).toList());
        }
        var prediction = PredictionResult.builder()
                .sampleId(sample.getSampleId())
                .sutVersion(config.getSutVersion())
                .output(output)
                .trace(List.of())
                .latencyMs(elapsed(started));
        if (config.getParameters().get("usageMapping") instanceof Map<?, ?> paths) {
            RestUsageMapping.apply(paths, output, prediction);
        }
        return prediction.build();
    }

    /**
     * 提取单个文档的标识。缺失时拒绝整次响应，避免跳过坏行导致排名前移。
     *
     * @param item 原始结果项。
     * @param field 单层字段名。
     * @return 字符串或整数标识。
     */
    private Object extractId(Object item, String field) {
        if (item instanceof Map<?, ?> document) {
            Object id = document.get(field);
            if (id instanceof Integer || id instanceof Long
                    || id instanceof String text && !text.isBlank() && text.length() <= 256) {
                return id;
            }
        }
        throw SutCalls.failure("SUT_INVALID_RESPONSE");
    }

    /**
     * 执行受控 JSON 传输并保留响应元数据，供 Agent 适配器处理。
     *
     * @param sample 当前输入。
     * @param config 固定配置。
     * @param credential 延迟取密。
     * @return 已验证安全边界的原始 JSON 响应。
     */
    Map<String, Object> invoke(DataSample sample, SutConfig config, Supplier<byte[]> credential) {
        return invoke(sample, config, credential, authorizationFormat(config.getParameters()));
    }

    /**
     * 使用选定的鉴权格式执行 JSON 请求。
     *
     * @param sample 当前输入。
     * @param config 固定配置。
     * @param credential 延迟取密。
     * @param format Authorization 值格式。
     * @return 原始 JSON 对象。
     */
    private Map<String, Object> invoke(
            DataSample sample, SutConfig config, Supplier<byte[]> credential, AuthorizationFormat format) {
        var request = LimitedJsonPath.request(sample.getPayload(), config.getParameters());
        return SutCalls.retry(() -> transport.exchange(config, request, "application/json", credential, format, this::read));
    }

    /**
     * 从固定版本配置解析鉴权格式，旧版本继续采用标准 Bearer。
     *
     * @param parameters 固定配置。
     * @return 已校验的鉴权格式。
     */
    AuthorizationFormat authorizationFormat(Map<String, Object> parameters) {
        return switch (text(parameters, "authorizationMode")) {
            case null -> AuthorizationFormat.BEARER;
            case "BEARER" -> AuthorizationFormat.BEARER;
            case "RAW" -> AuthorizationFormat.RAW;
            default -> throw invalid();
        };
    }

    /**
     * 读取有界响应并防止响应反射秘密。
     *
     * @param input 响应流。
     * @param secret 当前临时凭证。
     * @return JSON 对象。
     * @throws IOException 读取或解析失败。
     */
    Map<String, Object> read(InputStream input, byte[] secret) throws IOException {
        byte[] bytes = input.readNBytes(SutHttpTransport.MAX_BYTES + 1);
        if (bytes.length > SutHttpTransport.MAX_BYTES) {
            throw SutCalls.failure("SUT_RESPONSE_TOO_LARGE");
        }
        var result = json.readValue(new String(bytes, StandardCharsets.UTF_8), OBJECT);
        SutHttpTransport.rejectEcho(json.writeValueAsString(result), secret);
        return result;
    }
}
