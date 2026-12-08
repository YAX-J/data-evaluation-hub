package com.hub.eval.scheduler;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.model.DataSample;
import com.hub.eval.sut.OpenAiCompatibleSutAdapter;
import com.hub.eval.sut.SutEndpointPolicy;
import com.hub.eval.sut.SutExecutionProperties;
import com.hub.eval.sut.SutHttpTransport;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 使用专用本机 Redis 与 WireMock 验证真实限流及跨执行缓存。 */
@EnabledIfEnvironmentVariable(named = "HUB_IT_REDIS_PORT", matches = "[0-9]{1,5}")
class InferenceRedisIT {

    /** 首次调用远端，第二次全量命中、无新增 WireMock 调用且计量归零。 */
    @Test
    void replaysAllPredictionsWithoutRemoteCalls() throws Exception {
        int redisPort = Integer.parseInt(System.getenv("HUB_IT_REDIS_PORT"));
        var server = new WireMockServer(options().dynamicPort().bindAddress("127.0.0.1"));
        server.start();
        var redis = new RedisProperties();
        redis.setHost("127.0.0.1");
        redis.setPort(redisPort);
        var redisson = new InferenceRedisConfiguration().inferenceRedisson(redis);
        var factory = new LettuceConnectionFactory(redis.getHost(), redisPort);
        factory.afterPropertiesSet();
        var template = new StringRedisTemplate(factory);
        var properties = new SutExecutionProperties();
        properties.setPrivateOrigins(Set.of("http://127.0.0.1:" + server.port()));
        var json = new ObjectMapper();
        var transport = new SutHttpTransport(new SutEndpointPolicy(properties), json,
                Optional.of(new InferenceRateLimiter(redisson, properties)));
        try {
            server.stubFor(post(urlEqualTo("/chat")).willReturn(aResponse().withBody("""
                    {"choices":[{"message":{"content":"ok"}}],"usage":{"prompt_tokens":3,"completion_tokens":2}}
                    """)));
            var adapter = new OpenAiCompatibleSutAdapter(transport, json);
            var configuration = new SutConfig("it-" + UUID.randomUUID(), "v1",
                    URI.create("http://127.0.0.1:" + server.port() + "/chat"), null, Map.of("model", "fixture", "stream", false));
            String hash = adapter.canonicalConfigHash(configuration);
            var firstExecutor = new InferenceCache(redisson, template, json);
            var secondExecutor = new InferenceCache(redisson, template, json);
            var initial = new ArrayList<InferenceSampleOutcome>();
            var replay = new ArrayList<InferenceSampleOutcome>();
            for (int index = 0; index < 4; index++) {
                var sample = new DataSample("first-" + index, Modality.TEXT, DataSplit.EVAL, List.of(),
                        List.of(), Map.of("prompt", "sample " + index));
                var duplicate = new DataSample("replay-" + index, Modality.TEXT, DataSplit.EVAL, List.of(),
                        List.of(), sample.getPayload());
                firstExecutor.execute(adapter, configuration, hash, sample, () -> null, initial::add);
                secondExecutor.execute(adapter, configuration, hash, duplicate, () -> null, replay::add);
            }
            assertThat(initial).allSatisfy(sample -> assertThat(sample.getBilledTokens()).isEqualTo(5));
            assertThat(replay).allSatisfy(sample -> {
                assertThat(sample.getBilledTokens()).isZero();
                assertThat(sample.getPrediction().getSampleId()).startsWith("replay-");
            });
            server.verify(4, postRequestedFor(urlEqualTo("/chat")));
        } finally {
            transport.close();
            factory.destroy();
            redisson.shutdown();
            server.stop();
        }
    }
}
