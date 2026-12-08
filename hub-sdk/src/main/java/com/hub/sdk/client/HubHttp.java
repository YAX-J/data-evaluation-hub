package com.hub.sdk.client;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fasterxml.jackson.module.paramnames.ParameterNamesModule;
import com.hub.core.enums.ErrorCode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/** 只向同一受控网关发送请求，并统一处理会话、超时和安全错误。 */
final class HubHttp {

    /** 与分页上限配合使用的单条响应字节限制。 */
    private static final int MAX_RESPONSE_BYTES = 16 * 1024 * 1024;

    /** 服务器短暂繁忙或网关故障，适用于请求键保护的重试。 */
    private static final Set<Integer> RETRY_STATUS = Set.of(429, 502, 503, 504);

    /** 仅回传已知的平台错误码。 */
    private static final Set<String> ERROR_CODES = Arrays.stream(ErrorCode.values())
            .map(Enum::name).collect(Collectors.toUnmodifiableSet());

    /** 网关根地址。 */
    private final String base;

    /** 当前客户端自己的会话来源。 */
    private final HubClient.Builder options;

    /** 保证凭证不会跟随重定向。 */
    private final HttpClient client;

    /** 并发首次登录或更新时仅发起一次会话交换。 */
    private volatile Session session;

    /** 注册已发布 DTO 的 JavaBean 构造参数及时间处理。 */
    final ObjectMapper json = new ObjectMapper()
            .registerModule(new ParameterNamesModule(JsonCreator.Mode.PROPERTIES))
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    /**
     * 创建当前客户端独占的网关连接。
     *
     * @param options 已校验的不可见连接配置。
     */
    HubHttp(HubClient.Builder options) {
        this.options = options.copy();
        base = options.endpoint.toASCIIString().replaceFirst("/+$", "") + "/api/v1";
        client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(options.timeout).build();
        if (options.cookie != null) {
            session = new Session(cookie(options.cookie), options.csrf == null ? null : cookie(options.csrf));
        }
    }

    /** 关闭客户端及其连接池。 */
    void close() {
        client.close();
    }

    /**
     * 串行化同一请求的重试并复用其内容及幂等键。
     *
     * @param method HTTP 方法。
     * @param path SDK 内部定义的公开资源路径。
     * @param body 可重复发布的请求体。
     * @param contentType 请求体类型。
     * @param key 可选幂等键。
     * @param deadline 所有等待共享的单调截止时间。
     * @return 已验证成功的响应正文。
     */
    byte[] call(
            String method, String path, BodyPublisher body, String contentType, String key, long deadline) {
        Session auth = authenticate(null, deadline);
        boolean refreshed = false;
        int attempt = 1;
        while (true) {
            var request = builder(path, deadline).header("Cookie", auth.cookieHeader());
            if (key != null) {
                if (auth.csrf == null) {
                    throw local("CSRF_REQUIRED", "写操作需要当前会话的 CSRF 令牌");
                }
                request.header("Idempotency-Key", key).header("X-XSRF-TOKEN", auth.csrf);
            }
            if (contentType != null) {
                request.header("Content-Type", contentType);
            }
            HttpResponse<byte[]> response;
            try {
                response = send(request.method(method, body).build(), deadline);
            } catch (HubClientException exception) {
                if (!exception.getCode().equals("TRANSPORT_ERROR") || attempt >= options.attempts) {
                    throw exception;
                }
                pause(Duration.ofMillis(100L << (attempt - 1)), deadline);
                attempt++;
                continue;
            }
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return response.body();
            }
            if (status == 401 && !refreshed && options.cookie == null) {
                auth = authenticate(auth, deadline);
                refreshed = true;
                continue;
            }
            if (!RETRY_STATUS.contains(status) || attempt >= options.attempts) {
                throw failure(response);
            }
            pause(retryDelay(response, attempt), deadline);
            attempt++;
        }
    }

    /**
     * 在首次调用或服务端拒绝旧会话时获取真实会话和轮换令牌。
     *
     * @param rejected 已被拒绝的实例，首次调用时为空。
     * @param deadline 调用截止时间。
     * @return 当前可用会话。
     */
    private synchronized Session authenticate(Session rejected, long deadline) {
        if (session != null && session != rejected) {
            return session;
        }

        var bootstrap = send(builder("/auth/me", deadline).GET().build(), deadline);
        if (bootstrap.statusCode() != 401 && bootstrap.statusCode() != 200) {
            throw failure(bootstrap);
        }
        var anonymous = parseCookies(bootstrap);
        var exchange = builder(options.token == null ? "/auth/login" : "/auth/token/session", deadline)
                .header("Cookie", anonymous.cookieHeader())
                .header("X-XSRF-TOKEN", anonymous.csrf);
        if (options.token == null) {
            exchange.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(encode(
                            Map.of("username", options.username, "password", options.password))));
        } else {
            exchange.header("Authorization", "Bearer " + options.token).POST(HttpRequest.BodyPublishers.noBody());
        }
        var response = send(exchange.build(), deadline);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw failure(response);
        }
        session = parseCookies(response);
        return session;
    }

    /**
     * 读取平台下发的两种会话 Cookie，仅用于当前用户指定的网关。
     *
     * @param response 当前网关响应。
     * @return 可用于后续请求的会话。
     */
    private Session parseCookies(HttpResponse<byte[]> response) {
        String id = null;
        String csrf = null;
        try {
            for (String header : response.headers().allValues("Set-Cookie")) {
                for (var stored : HttpCookie.parse(header)) {
                    if (stored.getMaxAge() == 0 || stored.getValue().isBlank()) {
                        continue;
                    }
                    if (stored.getName().equals("HUB_SESSION")) {
                        id = cookie(stored.getValue());
                    } else if (stored.getName().equals("XSRF-TOKEN")) {
                        csrf = cookie(stored.getValue());
                    }
                }
            }
        } catch (IllegalArgumentException exception) {
            throw local("INVALID_SESSION", "网关返回了无效会话");
        }
        if (id == null || csrf == null) {
            throw local("INVALID_SESSION", "网关未下发完整的会话与 CSRF 令牌");
        }
        return new Session(id, csrf);
    }

    /**
     * 创建受限请求。
     *
     * @param path 内部构造的网关路径。
     * @param deadline 请求截止时间。
     * @return HTTP 请求生成器。
     */
    private HttpRequest.Builder builder(String path, long deadline) {
        return HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofNanos(Math.min(options.timeout.toNanos(), remaining(deadline))))
                .header("Accept", "application/json");
    }

    /**
     * 等待有界响应，包括整个响应正文的读取。
     *
     * @param request 固定网关请求。
     * @param deadline 全局截止时间。
     * @return HTTP 响应。
     */
    private HttpResponse<byte[]> send(HttpRequest request, long deadline) {
        long budget = Math.min(options.timeout.toNanos(), remaining(deadline));
        var response = client.sendAsync(request, ignored -> new BoundedBody());
        try {
            return response.get(budget, TimeUnit.NANOSECONDS);
        } catch (TimeoutException exception) {
            response.cancel(true);
            throw local("TRANSPORT_ERROR", "连接平台或读取响应超时");
        } catch (InterruptedException exception) {
            response.cancel(true);
            Thread.currentThread().interrupt();
            throw local("INTERRUPTED", "平台请求被中断");
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof HubClientException safe) {
                throw safe;
            }
            throw local("TRANSPORT_ERROR", "平台暂时不可达");
        }
    }

    /**
     * 编码对外公开契约，不回显用户提供的配置。
     *
     * @param value 请求或样本对象。
     * @return UTF-8 JSON 字节。
     */
    byte[] encode(Object value) {
        try {
            return json.writeValueAsBytes(value);
        } catch (JsonProcessingException exception) {
            throw local("INVALID_REQUEST", "请求或样本无法序列化");
        }
    }

    /**
     * 将 HTTP 错误降级为固定安全信息。
     *
     * @param response 失败响应。
     * @return 安全错误。
     */
    private HubClientException failure(HttpResponse<byte[]> response) {
        String code = "HTTP_" + response.statusCode();
        String id = null;
        try {
            JsonNode body = json.readTree(response.body());
            if (body != null) {
                String declared = body.path("code").asText();
                String requestId = body.path("requestId").asText();
                if (ERROR_CODES.contains(declared) || "CONTROL_PLANE_REJECTED".equals(declared)) {
                    code = declared;
                }
                if (requestId.matches("[a-f0-9-]{36}")) {
                    id = requestId;
                }
            }
        } catch (IOException exception) {
            // 非 JSON 错误不回显正文。
        }
        return new HubClientException(response.statusCode(), code, id, "平台请求失败");
    }

    /**
     * 使用有界退避并尽可能尊重服务器建议的等待秒数。
     *
     * @param response 限流或不可用响应。
     * @param attempt 已执行次数。
     * @return 建议退避时间。
     */
    private Duration retryDelay(HttpResponse<byte[]> response, int attempt) {
        var header = response.headers().firstValue("Retry-After").orElse("");
        if (header.matches("[0-9]{1,9}")) {
            return Duration.ofSeconds(Math.min(10, Long.parseLong(header)));
        }
        return Duration.ofMillis(100L << (attempt - 1));
    }

    /**
     * 校验 Cookie 的安全可传输子集。
     *
     * @param value Cookie 或 CSRF 值。
     * @return 合法原值。
     */
    private static String cookie(String value) {
        if (!value.matches("[A-Za-z0-9._+%/=\\-]{1,512}")) {
            throw new IllegalArgumentException("会话令牌格式不合法");
        }
        return value;
    }

    /**
     * 创建固定文案的本地失败。
     *
     * @param code 稳定错误码。
     * @param message 安全文案。
     * @return 安全错误。
     */
    static HubClientException local(String code, String message) {
        return new HubClientException(0, code, null, message);
    }

    /**
     * 读取可用时间，超时后不再发送请求。
     *
     * @param deadline 单调截止时间。
     * @return 剩余纳秒。
     */
    static long remaining(long deadline) {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) {
            throw local("TIMEOUT", "超过平台等待时间");
        }
        return nanos;
    }

    /**
     * 等待下一次尝试或状态轮询。
     *
     * @param delay 希望等待的时长。
     * @param deadline 单调截止时间。
     */
    static void pause(Duration delay, long deadline) {
        try {
            TimeUnit.NANOSECONDS.sleep(Math.min(delay.toNanos(), remaining(deadline)));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw local("INTERRUPTED", "平台请求被中断");
        }
    }

    /** 只保存在实例内存中的会话数据。 */
    private static final class Session {

        /** 平台会话 Cookie。 */
        private final String id;

        /** 配套令牌，受控读取模式允许为空。 */
        private final String csrf;

        /**
         * 使用已验证值构造会话。
         *
         * @param id 会话 Cookie。
         * @param csrf CSRF 值。
         */
        private Session(String id, String csrf) {
            this.id = id;
            this.csrf = csrf;
        }

        /**
         * 以服务端识别的标准名称发送会话。
         *
         * @return Cookie 请求头。
         */
        private String cookieHeader() {
            return "HUB_SESSION=" + id;
        }
    }

    /** 受限读取完整响应，超出预算立即取消远端流。 */
    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {

        /** 完整响应完成信号。 */
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();

        /** 有界字节累积。 */
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        /** 用于对超限数据取消订阅。 */
        private Flow.Subscription subscription;

        /** {@inheritDoc} */
        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        /** {@inheritDoc} */
        @Override
        public void onSubscribe(Flow.Subscription target) {
            subscription = target;
            subscription.request(1);
        }

        /** {@inheritDoc} */
        @Override
        public void onNext(List<ByteBuffer> data) {
            for (var buffer : data) {
                if (buffer.remaining() > MAX_RESPONSE_BYTES - bytes.size()) {
                    subscription.cancel();
                    result.completeExceptionally(local("RESPONSE_TOO_LARGE", "平台响应超过大小限制"));
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }

        /** {@inheritDoc} */
        @Override
        public void onError(Throwable error) {
            result.completeExceptionally(error);
        }

        /** {@inheritDoc} */
        @Override
        public void onComplete() {
            result.complete(bytes.toByteArray());
        }
    }
}
