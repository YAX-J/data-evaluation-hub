package com.hub.eval.sut;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.exception.SutInvocationException;
import com.hub.eval.scheduler.InferenceRateLimiter;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.springframework.stereotype.Component;

/** 出站 HTTP 连接禁用代理与跳转，每次请求固定已核验的解析结果。 */
@Component
public class SutHttpTransport {

    /** 请求和完整响应大小上界。 */
    static final int MAX_BYTES = 4 * 1024 * 1024;

    /** 地址访问规则。 */
    private final SutEndpointPolicy policy;

    /** 安全 JSON 序列化。 */
    private final ObjectMapper mapper;

    /** 实际发出请求前取得项目级令牌。 */
    private final Optional<InferenceRateLimiter> rateLimiter;

    /** 共享连接管理和调用超时。 */
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(3))
            .readTimeout(Duration.ofSeconds(10))
            .callTimeout(Duration.ofSeconds(20))
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .proxy(Proxy.NO_PROXY)
            .build();

    /**
     * 创建受保护的适配器连接工厂。
     *
     * @param policy 地址策略。
     * @param mapper JSON 对象映射。
     * @param rateLimiter 启用中间件时的跨实例限流。
     */
    public SutHttpTransport(SutEndpointPolicy policy, ObjectMapper mapper, Optional<InferenceRateLimiter> rateLimiter) {
        this.policy = policy;
        this.mapper = mapper;
        this.rateLimiter = rateLimiter;
    }

    /** 关闭适配器共享 HTTP 连接和工作线程。 */
    @PreDestroy
    public void close() {
        client.connectionPool().evictAll();
        client.dispatcher().executorService().shutdown();
    }

    /**
     * 执行一次 POST，响应处理器在连接内读取，凭证只在本次请求中使用。
     *
     * @param config 固定调用配置。
     * @param body 请求体。
     * @param accept 允许的响应类型。
     * @param credential 延迟取密。
     * @param reader 流式解码。
     * @param <T> 响应类型。
     * @return 已解码响应。
     */
    <T> T exchange(
            SutConfig config,
            Map<String, Object> body,
            String accept,
            Supplier<byte[]> credential,
            ResponseReader<T> reader) {
        return exchange(config, body, accept, credential, AuthorizationFormat.BEARER, reader);
    }

    /**
     * 以指定 Authorization 格式调用目标，沿用凭证绑定、HTTPS 与响应脱敏校验。
     *
     * @param config 固定调用配置。
     * @param body 请求体。
     * @param accept 允许的响应类型。
     * @param credential 延迟取密。
     * @param format 已校验的鉴权格式。
     * @param reader 响应解码。
     * @param <T> 响应类型。
     * @return 已解码响应。
     */
    <T> T exchange(
            SutConfig config,
            Map<String, Object> body,
            String accept,
            Supplier<byte[]> credential,
            AuthorizationFormat format,
            ResponseReader<T> reader) {
        var endpoint = config.getEndpoint();
        policy.requireCredentialDestination(config);
        var addresses = policy.resolve(endpoint, false, config.getCredentialRef() != null);
        var connection = client.newBuilder().dns(host -> {
            if (!endpoint.getHost().replace("[", "").replace("]", "").equalsIgnoreCase(host)) {
                throw new UnknownHostException();
            }
            return addresses;
        }).build();

        byte[] secret = null;
        try {
            byte[] json = mapper.writeValueAsBytes(body);
            if (json.length > MAX_BYTES) {
                throw SutCalls.failure("SUT_INVALID_INPUT");
            }
            var request = new Request.Builder().url(endpoint.toString()).header("Accept", accept)
                    .post(RequestBody.create(json, MediaType.get("application/json")));
            rateLimiter.ifPresent(limiter -> limiter.acquire(config.getProjectId(), config.getTargetId()));
            if (config.getCredentialRef() != null) {
                secret = credential.get();
                String value = bearer(secret);
                request.header("Authorization", format == AuthorizationFormat.RAW ? value : "Bearer " + value);
            }

            try (var response = connection.newCall(request.build()).execute()) {
                if (response.code() == 429) {
                    throw SutCalls.failure("SUT_RATE_LIMITED");
                }
                if (response.code() == 503) {
                    throw SutCalls.failure("SUT_UNAVAILABLE");
                }
                if (!response.isSuccessful() || response.body() == null) {
                    throw SutCalls.failure("SUT_HTTP_ERROR");
                }
                return reader.read(response.body().byteStream(), secret);
            }
        } catch (SutInvocationException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw SutCalls.failure("SUT_TRANSPORT_OR_FORMAT_ERROR");
        } finally {
            if (secret != null) {
                Arrays.fill(secret, (byte) 0);
            }
        }
    }

    /** 受支持的 Authorization 值格式。 */
    enum AuthorizationFormat {

        /** 添加标准 Bearer 前缀。 */
        BEARER,

        /** 直接发送经过校验的凭证值。 */
        RAW
    }

    /**
     * 生成 HTTP 和 gRPC 通用 Bearer 值，拒绝控制字符。
     *
     * @param secret 临时秘密。
     * @return 单次请求的鉴权值。
     */
    static String bearer(byte[] secret) {
        if (secret == null || secret.length == 0 || secret.length > 8192) {
            throw SutCalls.failure("SUT_CREDENTIAL_UNAVAILABLE");
        }
        for (byte value : secret) {
            if (value <= 32 || value >= 127) {
                throw SutCalls.failure("SUT_CREDENTIAL_INVALID");
            }
        }
        return new String(secret, StandardCharsets.US_ASCII);
    }

    /**
     * 防止上游反射当前凭证时被当作正常预测保存。
     *
     * @param text 下游响应文本。
     * @param secret 当前临时秘密。
     */
    static void rejectEcho(String text, byte[] secret) {
        if (secret != null && text.contains(bearer(secret))) {
            throw SutCalls.failure("SUT_CREDENTIAL_REFLECTED");
        }
    }

    /** 可在连接关闭前处理 JSON 或流式响应。 */
    @FunctionalInterface
    interface ResponseReader<T> {

        /**
         * 处理当前连接的响应。
         *
         * @param input 响应流。
         * @param secret 当前请求凭证，可为空。
         * @return 解码后的结果。
         * @throws IOException 响应读取或解析错误。
         */
        T read(InputStream input, byte[] secret) throws IOException;
    }
}
