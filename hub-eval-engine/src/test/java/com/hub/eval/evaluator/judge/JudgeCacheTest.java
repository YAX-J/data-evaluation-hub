package com.hub.eval.evaluator.judge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.JudgeVote;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** 裁判缓存只对相同项目和内容免计费用。 */
class JudgeCacheTest {

    /** 缓存命中、正反向隔离、跨项目隔离和 Redis 异常降级。 */
    @Test
    @SuppressWarnings("unchecked")
    void isolatesJudgmentsAndFallsBack() {
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var data = new HashMap<String, String>();
        when(values.get(anyString())).thenAnswer(call -> data.get(call.getArgument(0)));
        doAnswer(call -> data.put(call.getArgument(0), call.getArgument(1)))
                .when(values).set(anyString(), anyString(), any(Duration.class));
        var cache = new JudgeCache(redis, new ObjectMapper());
        var calls = new AtomicInteger();
        Supplier<JudgeVote> compute = () -> {
            calls.incrementAndGet();
            var vote = new JudgeVote();
            vote.setWinner("LEFT");
            vote.setLeftScore(1.0);
            vote.setRightScore(0.0);
            vote.setReason("ok");
            return vote;
        };
        var key = List.of("pairwise", "left", "right");
        cache.resolve("a", key, compute);
        cache.resolve("a", key, compute);
        assertEquals(1, calls.get());
        cache.resolve("b", key, compute);
        cache.resolve("a", List.of("pairwise", "right", "left"), compute);
        assertEquals(3, calls.get());
        when(redis.opsForValue()).thenThrow(new IllegalStateException());
        cache.resolve("a", key, compute);
        assertEquals(4, calls.get());
    }
}
