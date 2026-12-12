package com.hub.eval.gate;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.gate.GateRuleConfig;
import com.hub.core.dto.gate.GateRunRequest;
import com.hub.core.enums.ComparisonOperator;
import com.hub.core.exception.HubException;
import com.hub.core.vo.gate.GateConfigurationVO;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 发布身份、样本覆盖和工程观测必须同时可信。 */
class ReleaseEvidenceTest {

    /** 旧提交、事后补签和抽样候选都不能放行。 */
    @Test
    void requiresFrozenFullRelease() {
        var request = new GateRunRequest();
        request.setCommitSha("a".repeat(40));
        var body = new EvalRunRequest();
        assertThrows(HubException.class, () -> GateService.requireRelease(run(body), request));
        body.setCommitSha("b".repeat(40));
        assertThrows(HubException.class, () -> GateService.requireRelease(run(body), request));
        body.setCommitSha(request.getCommitSha());
        body.setSamplingRate(new BigDecimal("0.05"));
        assertThrows(HubException.class, () -> GateService.requireRelease(run(body), request));
        body.setSamplingRate(BigDecimal.ONE);
        assertDoesNotThrow(() -> GateService.requireRelease(run(body), request));
        request.setCommitSha(null);
        assertThrows(HubException.class, () -> GateService.requireRelease(run(body), request));
    }

    /** 即使碰巧全部未命中，普通任务也不能替代性能验收。 */
    @Test
    void requiresExplicitPerformanceMode() {
        var rule = new GateRuleConfig("p95", ComparisonOperator.LTE, 100.0, null, null, false, null);
        var policy = new GateConfigurationVO("id", "性能", "s", null, null, null, List.of(rule), true, null);
        var body = new EvalRunRequest();
        assertThrows(HubException.class, () -> GateService.requirePerformanceMode(policy, run(body)));
        body.setPerformanceMode(true);
        assertDoesNotThrow(() -> GateService.requirePerformanceMode(policy, run(body)));
    }

    /** 拒绝部分缺测、缓存命中、历史无标记行及空样本。 */
    @Test
    void requiresCompleteLiveObservations() {
        var row = new ObjectMapper().createObjectNode().put("observation_count", 4)
                .put("cached_observations", 4).put("hits", 0).put("latency_count", 4).put("ttft_count", 3);
        assertTrue(GateAnalytics.complete(row, "p95", 4));
        assertFalse(GateAnalytics.complete(row, "ttft", 4));
        assertFalse(GateAnalytics.complete(row, "p99", 0));
        assertFalse(GateAnalytics.complete(row.put("hits", 1), "cost_per_prediction", 4));
        assertFalse(GateAnalytics.complete(row.put("hits", 0).put("cached_observations", 3), "p95", 4));
    }

    /**
     * 创建固定提交的候选运行。
     *
     * @param body 本次提交。
     * @return 评测快照。
     */
    private EvalRunSnapshot run(EvalRunRequest body) {
        return new EvalRunSnapshot("task", body, "digest", Map.of(), OffsetDateTime.now());
    }
}
