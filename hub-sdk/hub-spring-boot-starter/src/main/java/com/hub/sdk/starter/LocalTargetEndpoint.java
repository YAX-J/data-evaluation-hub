package com.hub.sdk.starter;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.spi.sut.LocalSutHandler;
import jakarta.validation.Validator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/** 对本地业务 Bean 施加一次部署独立令牌、联调时限和有界 JSON 约束。 */
final class LocalTargetEndpoint {

    /** 与评测引擎 HTTP 传输共享的四 MiB 预算。 */
    private static final int MAX_BYTES = 4 * 1024 * 1024;

    /** 目标输入只能是 JSON 对象。 */
    private static final TypeReference<Map<String, Object>> INPUT = new TypeReference<>() {};

    /** 只用于常量时间比较的配置值。 */
    private final byte[] token;

    /** 本次启动允许联调的截止时间。 */
    private final Instant expiresAt;

    /** 业务 Bean。 */
    private final LocalSutHandler handler;

    /** 有界 JSON 编解码器。 */
    private final ObjectMapper json;

    /** 本地输出契约约束。 */
    private final Validator validator;

    /** 联调窗口计时。 */
    private final Clock clock;

    /**
     * 验证启用时的配置并固定过期时间。
     *
     * @param options 目标配置。
     * @param handler 业务 Bean。
     * @param json JSON 编解码器。
     * @param validator 输出契约验证。
     * @param clock 当前时钟。
     */
    LocalTargetEndpoint(
            HubSdkProperties.Target options, LocalSutHandler handler, ObjectMapper json, Validator validator, Clock clock) {
        if (options.getToken() == null || !options.getToken().matches("[A-Za-z0-9._~-]{32,200}")) {
            throw new IllegalArgumentException("启用本地被测目标时需要独立的 Bearer 令牌");
        }
        Duration ttl = options.getTtl();
        if (ttl == null || ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofHours(24)) > 0) {
            throw new IllegalArgumentException("联调窗口需为正时长且不超过 24 小时");
        }
        this.token = options.getToken().getBytes(StandardCharsets.UTF_8);
        this.expiresAt = clock.instant().plus(ttl);
        this.handler = handler;
        this.json = json;
        this.validator = validator;
        this.clock = clock;
    }

    /**
     * 在授权后调用业务 Bean，禁止回显错误详情或凭证。
     *
     * @param request 实际 HTTP 请求。
     * @return 受限的 JSON 推理响应。
     */
    ServerResponse predict(ServerRequest request) {
        String authorization = request.headers().firstHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.length() > 207
                || !MessageDigest.isEqual(token, authorization.substring(7).getBytes(StandardCharsets.UTF_8))) {
            return ServerResponse.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                    .cacheControl(CacheControl.noStore()).build();
        }
        if (!clock.instant().isBefore(expiresAt)) {
            return ServerResponse.status(HttpStatus.GONE).cacheControl(CacheControl.noStore()).build();
        }
        if (!request.headers().contentType().filter(MediaType.APPLICATION_JSON::isCompatibleWith).isPresent()) {
            return ServerResponse.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).cacheControl(CacheControl.noStore()).build();
        }
        Map<String, Object> input;
        try {
            byte[] body = request.servletRequest().getInputStream().readNBytes(MAX_BYTES + 1);
            if (body.length > MAX_BYTES) {
                return ServerResponse.status(HttpStatus.PAYLOAD_TOO_LARGE).cacheControl(CacheControl.noStore()).build();
            }
            input = json.readerFor(INPUT)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(body);
            if (input == null) {
                return ServerResponse.badRequest().cacheControl(CacheControl.noStore()).build();
            }
        } catch (IOException exception) {
            return ServerResponse.badRequest().cacheControl(CacheControl.noStore()).build();
        }
        try {
            var result = handler.predict(input);
            if (result != null && validator.validate(result).isEmpty()) {
                byte[] body = json.writeValueAsBytes(result);
                if (body.length <= MAX_BYTES && !new String(body, StandardCharsets.UTF_8)
                        .contains(new String(token, StandardCharsets.UTF_8))) {
                    return ServerResponse.ok().contentType(MediaType.APPLICATION_JSON)
                            .cacheControl(CacheControl.noStore()).body(body);
                }
            }
        } catch (RuntimeException | IOException exception) {
            // 本地模型与序列化错误可能包含样本正文或部署凭证。
        }
        return ServerResponse.status(HttpStatus.BAD_GATEWAY).cacheControl(CacheControl.noStore()).build();
    }
}
