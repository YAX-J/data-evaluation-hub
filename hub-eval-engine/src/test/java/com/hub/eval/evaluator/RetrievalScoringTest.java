package com.hub.eval.evaluator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.model.DataSample;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.eval.evaluator.benchmark.BenchmarkSamples;
import com.hub.eval.evaluator.deterministic.ObjectiveMetrics;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 用星笺公开黄金集的离线策略排名与原汇总对账，不含问题、答案和文章正文。 */
class RetrievalScoringTest {

    /** 使用与运行时目录一致的客观指标。 */
    private final ObjectiveMetrics metrics = new ObjectiveMetrics();

    /** 只使用已绑定的评分计划，无需访问数据库。 */
    private final SuiteScoring.RunScoring plan = new SuiteScoring(null, null, new BenchmarkSamples())
            .new RunScoring("retrieval", Map.of(
                    metrics.recallAtK(), context(5), metrics.ndcg(), context(5), metrics.mrr(), context(10)));

    /**
     * 构造与星笺线性增益一致的指标参数。
     *
     * @param cutoff 排名截断值。
     * @return 评判上下文。
     */
    private EvaluationContext context(int cutoff) {
        return new EvaluationContext("project", "task", "suite", Map.of("k", cutoff, "gain", "linear"));
    }

    /**
     * 核对 eval_run_response 中五种策略的 Recall@5、nDCG@5 和完整十名内 MRR。
     *
     * @throws IOException 排名夹具无法读取。
     */
    @Test
    void replaysStellarGoldenRankings() throws IOException {
        var expected = Map.of(
                "dense", List.of(0.2083, 0.1093, 0.1333),
                "hybrid", List.of(0.4583, 0.3514, 0.55),
                "hybrid+rerank", List.of(0.2083, 0.1093, 0.1333),
                "sparse", List.of(1.0, 0.9119, 0.875),
                "sparse+floor", List.of(0.9167, 0.8775, 0.875));
        var totals = new HashMap<String, Map<String, Double>>();
        var json = new ObjectMapper();
        var type = new TypeReference<Map<String, Object>>() {};
        try (var input = getClass().getResourceAsStream("/stellar/retrieval.jsonl");
                var rows = json.readerFor(type).<Map<String, Object>>readValues(input)) {
            while (rows.hasNextValue()) {
                var row = rows.nextValue();
                var result = score(row.get("reference"), Map.of("value", row.get("ranked")));
                assertThat(result.getMetricFailures()).isEmpty();
                var sums = totals.computeIfAbsent((String) row.get("strategy"), key -> new HashMap<>());
                result.getMetrics().forEach((id, metric) -> sums.merge(id, metric.getScore(), Double::sum));
                sums.merge("count", 1.0, Double::sum);
            }
        }
        assertThat(totals.keySet()).isEqualTo(expected.keySet());
        expected.forEach((strategy, means) -> {
            var sums = totals.get(strategy);
            assertThat(sums.get("count")).isEqualTo(4);
            var names = List.of("recall-at-k", "ndcg-at-k", "mrr-at-k");
            for (int index = 0; index < names.size(); index++) {
                assertThat(sums.get("hub.metric." + names.get(index)) / 4)
                        .as(strategy + names.get(index)).isCloseTo(means.get(index), within(0.000051));
            }
        });
    }

    /** 数字和字符标识合并去重，空榜为零，缺榜和非法文档均为失败。 */
    @Test
    void distinguishesEmptyRankingFromMissingEvidence() {
        var labels = Map.of("2", 1);
        var duplicate = score(labels, Map.of("value", List.of(1, "1", 2), "text", "说明"));
        assertThat(duplicate.getMetrics().get(metrics.mrr().id()).getScore()).isEqualTo(0.5);
        assertThat(score(labels, Map.of("value", List.of())).getMetrics()).hasSize(3)
                .allSatisfy((name, metric) -> assertThat(metric.getScore()).isZero());
        assertThat(score(labels, Map.of("citations", List.of(2))).getMetricFailures()).hasSize(3);
        assertThat(score(labels, Map.of("value", List.of(""))).getMetricFailures()).hasSize(3);
        assertThat(score(labels, Map.of("value", List.of("\u00a0"))).getMetricFailures()).hasSize(3);
    }

    /** 拒绝缺标、零正例、非法增益、别名冲突与请求深度不足。 */
    @Test
    void rejectsUnscorableSamples() {
        for (var reference : List.of(Map.of(), Map.of("1", 0), Map.of("x", -1), Map.of("a", 33),
                Map.of("1", 1, "１", 2), Map.of("1", 1, "\u00a01", 2), List.of(1))) {
            assertThatThrownBy(() -> score(reference, Map.of())).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> plan.adapt(sample(Map.of("prompt", "问题", "topK", 10))))
                .isInstanceOf(IllegalArgumentException.class);
        for (var depth : List.of(0, 1.5, 9, 1001)) {
            assertThatThrownBy(() -> plan.adapt(sample(Map.of("prompt", "问题", "topK", depth,
                    "reference", Map.of("1", 1))))).isInstanceOf(IllegalArgumentException.class);
        }
    }

    /**
     * 创建固定分区样本。
     *
     * @param payload 原始数据。
     * @return 待适配样本。
     */
    private DataSample sample(Map<String, Object> payload) {
        return new DataSample("id", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), payload);
    }

    /**
     * 通过套件评分并检查投影前后没有覆盖原始预测。
     *
     * @param reference 分级相关性。
     * @param output 原始输出。
     * @return 评分结果。
     */
    private InferenceSampleOutcome score(Object reference, Map<String, Object> output) {
        var adapted = plan.adapt(sample(Map.of("prompt", "问题", "topK", 10, "reference", reference, "private", 1)));
        assertThat(plan.input(adapted).getPayload()).containsOnlyKeys("prompt", "topK");
        var prediction = new PredictionResult("id", "v1", output, null, null, null, null, List.of());
        var result = new InferenceSampleOutcome(adapted, "hash", prediction, null, 0);
        plan.score(result, adapted);
        assertThat(result.getPrediction().getOutput()).isEqualTo(output);
        return result;
    }
}
