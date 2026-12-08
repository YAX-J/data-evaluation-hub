package com.hub.controlplane.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.hub.clients.eval.InferenceServiceSignature;
import com.hub.controlplane.controller.task.InternalInferenceController;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.controlplane.service.auth.SessionCsrfService;
import com.hub.controlplane.service.task.InferenceTasks;
import com.hub.core.exception.HubException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** 专用取密协议绑定 TLS、签名、项目、任务及单次请求。 */
class InferenceCredentialProtocolTest {

    /** 只有有效 HTTPS 请求可以取密一次，返回后擦除暂存字节。 */
    @Test
    @SuppressWarnings("unchecked")
    void acceptsOnlyFreshSignedSecureRequestAndClearsTemporaryBytes() throws Exception {
        String key = "dedicated-inference-signing-fixture";
        String lease = "c".repeat(36);
        String nonce = "a".repeat(32);
        long time = Instant.now().getEpochSecond();
        var tasks = mock(InferenceTasks.class);
        var redis = mock(StringRedisTemplate.class);
        var keys = (ValueOperations<String, String>) mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(keys);
        when(keys.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true, false);
        byte[] secret = "isolated-test-fixture".getBytes(StandardCharsets.US_ASCII);
        when(tasks.consume("project", "task", lease)).thenReturn(secret);
        var controller = new InternalInferenceController(
                mock(InternalServiceGuard.class), tasks, mock(SessionCsrfService.class), redis, key);
        var http = new MockHttpServletRequest();
        var response = new MockHttpServletResponse();
        var signature = InferenceServiceSignature.sign(key, "project", "task", lease, time, nonce);
        assertThatThrownBy(
                        () ->
                                controller.consume(
                                        "project",
                                        "task",
                                        "hub-pipeline",
                                        lease,
                                        time,
                                        nonce,
                                        signature,
                                        http,
                                        response))
                .isInstanceOf(HubException.class);

        http.setSecure(true);
        assertThatThrownBy(
                        () ->
                                controller.consume(
                                        "other",
                                        "task",
                                        "hub-eval-engine",
                                        lease,
                                        time,
                                        nonce,
                                        signature,
                                        http,
                                        response))
                .isInstanceOf(HubException.class);
        assertThatThrownBy(
                        () ->
                                controller.consume(
                                        "project",
                                        "task",
                                        "hub-eval-engine",
                                        lease,
                                        time - 90,
                                        nonce,
                                        signature,
                                        http,
                                        response))
                .isInstanceOf(HubException.class);
        controller.consume(
                "project", "task", "hub-eval-engine", lease, time, nonce, signature, http, response);
        assertThat(response.getContentAsString()).isEqualTo("isolated-test-fixture");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(secret).containsOnly((byte) 0);
        assertThatThrownBy(
                        () ->
                                controller.consume(
                                        "project",
                                        "task",
                                        "hub-eval-engine",
                                        lease,
                                        time,
                                        nonce,
                                        signature,
                                        http,
                                        response))
                .isInstanceOf(HubException.class);
        verify(tasks, times(1)).consume("project", "task", lease);
    }
}
