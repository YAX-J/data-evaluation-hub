package com.hub.eval.scheduler;

import com.hub.clients.eval.InferenceServiceSignature;
import com.hub.core.exception.SutInvocationException;
import com.hub.core.vo.task.TaskLeaseVO;
import com.hub.eval.sut.SutExecutionProperties;
import com.hub.infra.security.AuthorizationProperties;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.springframework.stereotype.Component;

/** 通过专用 HTTPS 和租约签名请求单次内存凭证。 */
@Component
@RequiredArgsConstructor
public class InferenceCredentialClient {

    /** 允许控制面单次返回的最大秘密字节数。 */
    private static final int MAX_SECRET = 8192;

    /** 专用部署配置。 */
    private final SutExecutionProperties properties;

    /** 当前评测服务的内部调用方标识。 */
    private final AuthorizationProperties authorization;

    /** 不使用日志拦截器、重定向、环境代理或自动重试。 */
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(3))
            .callTimeout(Duration.ofSeconds(8))
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build();

    /**
     * 仅在准备建立真实下游连接时取密。
     *
     * @param lease 当前领取结果。
     * @return 需要由适配器擦除的临时秘密。
     */
    public byte[] consume(TaskLeaseVO lease) {
        var origin = properties.getCredentialService();
        String key = properties.getSigningKey();
        String serviceId = authorization.getServiceId();
        if (origin == null || !"https".equalsIgnoreCase(origin.getScheme()) || origin.getHost() == null
                || origin.getUserInfo() != null || origin.getQuery() != null || origin.getFragment() != null
                || key == null || key.length() < 32 || serviceId == null || serviceId.isBlank()) {
            throw unavailable();
        }
        String project = lease.getProjectId();
        String task = lease.getTask().getId();
        if (!project.matches("[A-Za-z0-9_-]{1,128}") || !task.matches("[A-Za-z0-9_-]{1,128}")) {
            throw unavailable();
        }
        long now = Instant.now().getEpochSecond();
        String nonce = UUID.randomUUID().toString().replace("-", "");
        var path = InferenceServiceSignature.PATH.replace("{projectId}", project).replace("{taskId}", task);
        var request = new Request.Builder().url(origin.resolve(path).toString())
                .header("X-Hub-Service", serviceId)
                .header("X-Hub-Lease", lease.getLeaseToken())
                .header("X-Hub-Signature-Time", Long.toString(now))
                .header("X-Hub-Signature-Nonce", nonce)
                .header("X-Hub-Signature",
                        InferenceServiceSignature.sign(key, project, task, lease.getLeaseToken(), now, nonce))
                .post(RequestBody.create(new byte[0], null)).build();

        try (var response = client.newCall(request).execute()) {
            var body = response.body();
            if (response.code() != 200 || body == null || body.contentLength() > MAX_SECRET) {
                throw unavailable();
            }
            byte[] secret = body.byteStream().readNBytes(MAX_SECRET + 1);
            if (secret.length == 0 || secret.length > MAX_SECRET) {
                Arrays.fill(secret, (byte) 0);
                throw unavailable();
            }
            return secret;
        } catch (IOException exception) {
            throw unavailable();
        }
    }

    /** 释放专用取密连接池。 */
    @PreDestroy
    public void close() {
        client.connectionPool().evictAll();
        client.dispatcher().executorService().shutdown();
    }

    /**
     * 创建不透传任何凭证、签名和响应的调用失败。
     *
     * @return 安全错误。
     */
    private SutInvocationException unavailable() {
        return new SutInvocationException("SUT_CREDENTIAL_UNAVAILABLE", false, "推理凭证通道不可用");
    }
}
