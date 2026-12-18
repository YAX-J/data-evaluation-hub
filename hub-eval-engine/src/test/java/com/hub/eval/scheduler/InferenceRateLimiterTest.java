package com.hub.eval.scheduler;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.hub.eval.sut.SutExecutionProperties;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateIntervalUnit;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;

/** 同时保留项目总上限和目标上限。 */
class InferenceRateLimiterTest {

    /** 同一目标重复调用只初始化一次，另一个目标独立申请。 */
    @Test
    void initializesEachScopeOnce() {
        var redis = mock(RedissonClient.class);
        var rate = mock(RRateLimiter.class);
        when(redis.getRateLimiter(anyString())).thenReturn(rate);
        when(rate.tryAcquire(1, 5, TimeUnit.SECONDS)).thenReturn(true);
        var config = new SutExecutionProperties();
        config.setRequestsPerSecond(20);
        config.setTargetRequestsPerSecond(4);
        var limiter = new InferenceRateLimiter(redis, config);
        limiter.acquire("p", "a");
        limiter.acquire("p", "a");
        limiter.acquire("p", "b");
        verify(rate).trySetRate(RateType.OVERALL, 20, 1, RateIntervalUnit.SECONDS);
        verify(rate, times(2)).trySetRate(RateType.OVERALL, 4, 1, RateIntervalUnit.SECONDS);
        verify(rate, times(6)).tryAcquire(1, 5, TimeUnit.SECONDS);
        when(rate.tryAcquire(1, 5, TimeUnit.SECONDS)).thenReturn(false);
        assertThrows(RuntimeException.class, () -> limiter.acquire("p", "a"));
    }
}
