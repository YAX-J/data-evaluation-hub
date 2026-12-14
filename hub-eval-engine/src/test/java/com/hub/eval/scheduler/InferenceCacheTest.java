package com.hub.eval.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.model.DataSample;
import com.hub.core.spi.sut.SutAdapter;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.eval.sut.SutFingerprint;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** 同项目和调用配置下的全量缓存重放免远程推理和取密。 */
class InferenceCacheTest {

    /** 重复数据集全部命中、样本重新绑定、同样内容跨项目必定未命中。 */
    @Test
    @SuppressWarnings("unchecked")
    void allSamplesHitByContentAndBillZeroAfterReplay() throws Exception {
        var redis = mock(StringRedisTemplate.class);
        var values = (ValueOperations<String, String>) mock(ValueOperations.class);
        Map<String, String> stored = new HashMap<>();
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenAnswer(invocation -> stored.get(invocation.getArgument(0)));
        doAnswer(invocation -> {
            stored.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(values).set(anyString(), anyString(), any(java.time.Duration.class));

        var locks = mock(RedissonClient.class);
        var lock = mock(RLock.class);
        when(locks.getLock(anyString())).thenReturn(lock);
        when(lock.tryLock(anyLong(), any(java.util.concurrent.TimeUnit.class))).thenReturn(true);
        var adapter = mock(SutAdapter.class);
        when(adapter.predict(any(), any(), any())).thenAnswer(invocation -> {
            DataSample sample = invocation.getArgument(0);
            return PredictionResult.builder().sampleId(sample.getSampleId()).sutVersion("v1")
                    .output(Map.of("text", "result")).latencyMs(1L).trace(List.of())
                    .inputTokens(3L).outputTokens(2L).usageComplete(false).build();
        });
        var cache = new InferenceCache(locks, redis, new ObjectMapper());
        var endpoint = URI.create("https://example.invalid");
        var config = new SutConfig("project", "v1", endpoint, "credential", Map.of("a", 1, "b", 2));
        var reordered = new SutConfig("project", "v1", endpoint, "credential", Map.of("b", 2, "a", 1));
        var first = new ArrayList<InferenceSampleOutcome>();
        var replay = new ArrayList<InferenceSampleOutcome>();
        for (int i = 0; i < 4; i++) {
            var body = Map.<String, Object>of("prompt", "sample " + i);
            var initial = new DataSample("first-" + i, Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), body);
            var duplicate = new DataSample("second-" + i, Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), body);
            cache.execute(adapter, config, SutFingerprint.config("test", config), initial, () -> null, first::add);
            cache.execute(adapter, reordered, SutFingerprint.config("test", reordered), duplicate,
                    () -> { throw new AssertionError("缓存命中不得取密"); }, replay::add);
        }
        assertThat(first).allSatisfy(item -> assertThat(item.getBilledTokens()).isEqualTo(5));
        assertThat(replay).allSatisfy(item -> {
            assertThat(item.getBilledTokens()).isZero();
            assertThat(item.getPrediction().getUsageComplete()).isFalse();
            assertThat(item.getPrediction().getInputTokens()).isEqualTo(3L);
            assertThat(item.getPrediction().getSampleId()).startsWith("second-");
        });
        verify(adapter, times(4)).predict(any(), any(), any());

        var other = new SutConfig("another", "v1", endpoint, "credential", config.getParameters());
        cache.execute(adapter, other, SutFingerprint.config("test", other), first.getFirst().getSample(),
                () -> null, first::add);
        verify(adapter, times(5)).predict(any(), any(), any());

        // 热缓存下仍需重新调用，且性能结果不可替换已有质量缓存。
        var snapshot = Map.copyOf(stored);
        var fresh = new ArrayList<InferenceSampleOutcome>();
        cache.predictFresh(adapter, config, first.getFirst().getSample(), () -> null, fresh::add);
        assertThat(fresh.getFirst().getBilledTokens()).isEqualTo(5);
        assertThat(fresh.getFirst().getCacheHit()).isFalse();
        verify(adapter, times(6)).predict(any(), any(), any());
        assertThat(stored).isEqualTo(snapshot);
    }
}
