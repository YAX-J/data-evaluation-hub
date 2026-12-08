package com.hub.eval.scheduler;

import com.hub.core.exception.SutInvocationException;
import com.hub.eval.sut.SutExecutionProperties;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.redisson.api.RateIntervalUnit;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 在项目维度对外发推理请求实施跨实例限流。 */
@Component
@Profile("middleware")
@RequiredArgsConstructor
public class InferenceRateLimiter {

    /** 实例共享的限流状态。 */
    private final RedissonClient redis;

    /** 部署层限流上界。 */
    private final SutExecutionProperties properties;

    /**
     * 每次实际下游尝试前获取令牌，Redis 不可用时关闭出站调用。
     *
     * @param project 可信项目标识。
     */
    public void acquire(String project) {
        var limiter = redis.getRateLimiter("hub:eval:inference:rate:" + project);
        try {
            limiter.trySetRate(RateType.OVERALL, properties.getRequestsPerSecond(), 1, RateIntervalUnit.SECONDS);
            if (!limiter.tryAcquire(1, 5, TimeUnit.SECONDS)) {
                throw new SutInvocationException("SUT_PROJECT_LIMITED", false, "项目推理限流繁忙");
            }
        } catch (SutInvocationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new SutInvocationException("SUT_RATE_LIMIT_UNAVAILABLE", false, "项目推理限流服务不可用");
        }
    }
}
