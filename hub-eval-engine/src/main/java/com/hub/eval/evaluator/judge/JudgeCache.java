package com.hub.eval.evaluator.judge;

import java.util.Set;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.JudgeVote;
import com.hub.eval.sut.SutFingerprint;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** 仅缓存已通过结构校验的裁判结论，缓存读写故障不能导致重复计费。 */
@Component
@Profile("middleware")
@ConditionalOnProperty(name = "hub.evaluation.judge.cache-enabled", havingValue = "true")
@RequiredArgsConstructor
public class JudgeCache {

    /** 与推理缓存共享受控 Redis。 */
    private final StringRedisTemplate redis;

    /** 结论序列化器。 */
    private final ObjectMapper json;

    /**
     * 以项目、模式、量表、模型与有序输入摘要寻址，键中不写原文。
     *
     * @param project 项目。
     * @param identity 评分协议、样本及预测摘要。
     * @param compute 缓存未命中时执行的真实调用，负责计量。
     * @return 已验证结论。
     */
    JudgeVote resolve(String project, List<?> identity, Supplier<JudgeVote> compute) {
        String key = "hub:eval:judge:v1:" + SutFingerprint.hash(List.of(project, identity));
        try {
            String body = redis.opsForValue().get(key);
            if (body != null && body.length() <= 16384) {
                var vote = json.readValue(body, JudgeVote.class);
                if (vote != null && vote.getWinner() != null && vote.getReason() != null
                        && !vote.getReason().isBlank() && vote.getReason().length() <= 2000
                        && Set.of("LEFT", "RIGHT", "TIE").contains(vote.getWinner())
                        && ("pairwise".equals(identity.getFirst()) || "TIE".equals(vote.getWinner()))
                        && vote.getLeftScore() != null && vote.getRightScore() != null
                        && vote.getLeftScore() >= 0 && vote.getLeftScore() <= 1
                        && vote.getRightScore() >= 0 && vote.getRightScore() <= 1) {
                    return vote;
                }
            }
        } catch (Exception ignored) {
            // Redis 不可用或历史值不可解码，只执行一次真实裁判。
            return compute.get();
        }

        var vote = compute.get();
        try {
            redis.opsForValue().set(key, json.writeValueAsString(vote), Duration.ofDays(7));
        } catch (Exception ignored) {
            // 已完成的调用不可因缓存故障重试。
        }
        return vote;
    }
}
