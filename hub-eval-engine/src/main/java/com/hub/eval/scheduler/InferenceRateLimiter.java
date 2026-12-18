package com.hub.eval.scheduler;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import com.hub.eval.sut.SutFingerprint;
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

    /** 初始化成功后短期复用，Redis 重启后可失效重建。 */
    private final Map<String, Long> initialized = new ConcurrentHashMap<>();

    /**
     * 每次实际下游尝试前获取令牌，Redis 不可用时关闭出站调用。
     *
     * @param project 可信项目标识。
     */
    public void acquire(String project) {
        acquire(project, null);
    }

    /**
     * 先限制单目标，避免热门目标消耗项目所有令牌。
     *
     * @param project 项目。
     * @param target 目标，旧配置可空。
     */
    public void acquire(String project, String target) {
        int limit = properties.getRequestsPerSecond();
        if (target != null) {
            int configured = properties.getTargetRequestsPerSecond();
            permit("hub:eval:inference:target:" + SutFingerprint.hash(List.of(project, target)),
                    configured > 0 ? Math.min(limit, configured) : limit, "SUT_TARGET_LIMITED");
        }
        permit("hub:eval:inference:rate:" + project, limit, "SUT_PROJECT_LIMITED");
    }

    /**
     * 每分钟刷新分布式限流器的初始化状态，故障后清除标记。
     *
     * @param key 限流器键。
     * @param limit 每秒配额。
     * @param code 限流错误码。
     */
    private void permit(String key, int limit, String code) {
        try {
            var limiter = redis.getRateLimiter(key);
            if (initialized.size() >= 8192) {
                initialized.clear();
            }
            initialized.compute(key, (name, expires) -> {
                long now = System.nanoTime();
                if (expires != null && expires > now) {
                    return expires;
                }
                limiter.trySetRate(RateType.OVERALL, limit, 1, RateIntervalUnit.SECONDS);
                return now + TimeUnit.MINUTES.toNanos(1);
            });
            if (!limiter.tryAcquire(1, 5, TimeUnit.SECONDS)) {
                throw new SutInvocationException(code, false, "推理限流繁忙");
            }
        } catch (SutInvocationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            initialized.remove(key);
            throw new SutInvocationException("SUT_RATE_LIMIT_UNAVAILABLE", false, "项目推理限流服务不可用");
        }
    }
}
