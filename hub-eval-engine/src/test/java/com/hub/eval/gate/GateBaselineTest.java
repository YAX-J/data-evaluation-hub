package com.hub.eval.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.hub.core.bo.eval.EvalMetricBinding;
import com.hub.core.bo.eval.EvalRunSnapshot;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.dto.gate.GateConfigurationRequest;
import com.hub.core.dto.gate.GateRuleConfig;
import com.hub.core.enums.BaselineMissingBehavior;
import com.hub.core.enums.BaselineMode;
import com.hub.core.enums.ComparisonOperator;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.gate.GateConfigurationVO;
import com.hub.eval.mapper.gate.GateStore;
import com.hub.eval.mapper.sut.EvaluationStore;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 动态基线只冻结本次审计，不改变策略定义。 */
class GateBaselineTest {

    /** 静态、无历史、最近放行策略分别解析。 */
    @Test
    void resolvesOnceWithoutMutatingPolicy() {
        var store = mock(GateStore.class);
        var service = new GateService(store, null, null, null, null, new GateDecision());
        var now = OffsetDateTime.now();
        var run = new EvalRunSnapshot("task", new EvalRunRequest(), "hash", Map.of(), now);
        var policy = new GateConfigurationVO("policy", "name", "suite", null, null, BaselineMissingBehavior.BLOCK,
                List.of(), true, now);
        assertThat(service.resolved("p", policy, run)).isSameAs(policy);
        policy.setBaselineMode(BaselineMode.LAST_PASSED_RELEASE);
        assertThat(service.resolved("p", policy, run).getBaselineTaskId()).isNull();
        when(store.lastPassed("p", "suite", now, false)).thenReturn(Optional.of(Map.entry("old", "target")));
        var execution = service.resolved("p", policy, run);
        assertThat(execution.getBaselineTaskId()).isEqualTo("old");
        assertThat(execution.getBaselineSutId()).isEqualTo("target");
        assertThat(policy.getBaselineTaskId()).isNull();
    }

    /** 保存策略时拦截工程指标分片、无退化容忍的显著性开关及动态基线混用固定任务。 */
    @Test
    void validatesSliceSignificanceAndDynamicBaselineConstraints() {
        var gates = mock(GateStore.class);
        var evaluations = mock(EvaluationStore.class);
        when(evaluations.bindings("p", "suite"))
                .thenReturn(List.of(new EvalMetricBinding("m", "hub.metric.exact-match", "1.0.0", Map.of())));
        var service = new GateService(gates, evaluations, null, null, null, new GateDecision());
        var http = new MockHttpServletRequest();
        http.setAttribute("hub.authorizedProject", "p");
        http.setAttribute("hub.authorizedPermission", Permission.GATE_WRITE);

        var engineeringSlice = new GateRuleConfig();
        engineeringSlice.setMetric("p95_latency_ms");
        engineeringSlice.setOperator(ComparisonOperator.LTE);
        engineeringSlice.setThreshold(500.0);
        engineeringSlice.setSliceTag("hard");
        var badSlice = request(List.of(engineeringSlice), BaselineMode.STATIC_TASK, null);
        assertThat(assertThrows(HubException.class, () -> service.save("p", null, badSlice, http)).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        var missingRegression = new GateRuleConfig();
        missingRegression.setMetric("hub.metric.exact-match");
        missingRegression.setOperator(ComparisonOperator.GTE);
        missingRegression.setThreshold(0.8);
        missingRegression.setRequireStatisticalSignificance(true);
        var badSig = request(List.of(missingRegression), BaselineMode.STATIC_TASK, null);
        assertThat(assertThrows(HubException.class, () -> service.save("p", null, badSig, http)).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);

        var validRule = new GateRuleConfig();
        validRule.setMetric("hub.metric.exact-match");
        validRule.setOperator(ComparisonOperator.GTE);
        validRule.setThreshold(0.8);
        validRule.setMaxRegression(0.05);
        validRule.setRequireStatisticalSignificance(true);
        var badDynamic = request(List.of(validRule), BaselineMode.LAST_PASSED_RELEASE, "fixed-task");
        assertThat(assertThrows(HubException.class, () -> service.save("p", null, badDynamic, http)).getErrorCode())
                .isEqualTo(ErrorCode.INVALID_ARGUMENT);
    }

    /**
     * 构造门禁配置请求。
     *
     * @param rules 规则列表。
     * @param mode 基线模式。
     * @param baselineTask 固定基线任务。
     * @return 请求体。
     */
    private GateConfigurationRequest request(List<GateRuleConfig> rules, BaselineMode mode, String baselineTask) {
        var req = new GateConfigurationRequest();
        req.setName("gate");
        req.setSuiteId("suite");
        req.setBaselineMode(mode);
        req.setBaselineTaskId(baselineTask);
        req.setBaselineMissingBehavior(BaselineMissingBehavior.BLOCK);
        req.setRules(rules);
        req.setEnabled(true);
        return req;
    }
}
