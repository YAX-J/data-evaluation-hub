package com.hub.eval.scheduler;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.model.DataSample;
import com.hub.core.spi.sut.SutAdapter;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.eval.sut.SutFingerprint;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.redisson.api.RedissonClient;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** 在项目和固定调用内容内共享推理结果，仅对真实下游成功调用计量。 */
@Component
@Profile("middleware")
@RequiredArgsConstructor
public class InferenceCache {

    /** 共享缓存与短期重复调用保护。 */
    private final RedissonClient locks;

    /** 只保存安全 JSON 的缓存。 */
    private final StringRedisTemplate redis;

    /** 应用 JSON 编解码器。 */
    private final ObjectMapper json;

    /**
     * 复用缓存或执行一次真实单样本调用。
     *
     * @param adapter 运行时适配器。
     * @param config 固定调用配置。
     * @param configHash 适配器及凭证修订绑定的指纹。
     * @param sample 当前样本。
     * @param credential 需要时才取密。
     * @param completed 负责在缓存发布前保存预测及实际计量的回调。
     * @throws InterruptedException 等待并发填充时任务已取消。
     */
    public void execute(
            SutAdapter adapter, SutConfig config, String configHash, DataSample sample, Supplier<byte[]> credential,
            Consumer<InferenceSampleOutcome> completed)
            throws InterruptedException {
        String sampleHash = SutFingerprint.sample(sample);
        String key = "hub:eval:inference:prediction:" + SutFingerprint.hash(
                List.of(config.getProjectId(), config.getSutVersion(), configHash, sampleHash));
        var cached = get(key);
        if (cached != null) {
            completed.accept(hit(sample, sampleHash, cached));
            return;
        }

        var lock = locks.getLock(key + ":fill");
        if (!lock.tryLock(65, TimeUnit.SECONDS)) {
            throw new IllegalStateException("推理缓存填充繁忙");
        }
        try {
            cached = get(key);
            if (cached != null) {
                completed.accept(hit(sample, sampleHash, cached));
                return;
            }

            var result = predictFresh(adapter, config, sample, credential, completed);
            try {
                redis.opsForValue().set(key, json.writeValueAsString(result), Duration.ofDays(7));
            } catch (JsonProcessingException | org.springframework.dao.DataAccessException exception) {
                // 缓存写入失败仍返回本次真实结果和用量，由持久化断点保障恢复。
            }
        } finally {
            try {
                lock.unlock();
            } catch (RuntimeException exception) {
                // Redis 锁看门狗在连接失效后释放；不要丢弃已完成调用的用量。
            }
        }
    }

    /**
     * 执行真实预测并保存计量。性能模式直接调用，不读写预测缓存或等待填充锁。
     *
     * @param adapter 运行时适配器。
     * @param config 固定配置。
     * @param sample 待测样本。
     * @param credential 按需读取凭证。
     * @param completed 持久化预测及计量。
     * @return 经过绑定检查的真实结果。
     */
    PredictionResult predictFresh(
            SutAdapter adapter, SutConfig config, DataSample sample, Supplier<byte[]> credential,
            Consumer<InferenceSampleOutcome> completed) {
        String sampleHash = SutFingerprint.sample(sample);
        var result = adapter.predict(sample, config, credential);
        if (!sample.getSampleId().equals(result.getSampleId())
                || !config.getSutVersion().equals(result.getSutVersion())) {
            throw new IllegalStateException("适配器返回的推理绑定不一致");
        }
        long input = result.getInputTokens() == null ? 0L : result.getInputTokens();
        long output = result.getOutputTokens() == null ? 0L : result.getOutputTokens();
        completed.accept(new InferenceSampleOutcome(sample, sampleHash, result, null, Math.addExact(input, output)));
        return result;
    }

    /**
     * 从共享缓存还原一个预测。
     *
     * @param key 内容地址。
     * @return 已缓存预测或空。
     */
    private PredictionResult get(String key) {
        String value = redis.opsForValue().get(key);
        if (value == null) {
            return null;
        }
        try {
            return json.readValue(value, PredictionResult.class);
        } catch (JsonProcessingException exception) {
            return null;
        }
    }

    /**
     * 将内容级预测关联到本次样本，并对本次运行计零用量。
     *
     * @param sample 当前样本。
     * @param hash 样本内容指纹。
     * @param cached 已缓存预测。
     * @return 当前样本结果。
     */
    private InferenceSampleOutcome hit(DataSample sample, String hash, PredictionResult cached) {
        var result = PredictionResult.builder()
                .sampleId(sample.getSampleId())
                .sutVersion(cached.getSutVersion())
                .output(cached.getOutput())
                .trace(cached.getTrace())
                .latencyMs(cached.getLatencyMs())
                .ttftMs(cached.getTtftMs())
                .tpotMs(cached.getTpotMs())
                .inputTokens(cached.getInputTokens())
                .outputTokens(cached.getOutputTokens())
                .usageComplete(cached.getUsageComplete())
                .build();
        return new InferenceSampleOutcome(sample, hash, result, null, 0L, true);
    }
}
