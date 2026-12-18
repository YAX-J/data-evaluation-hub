package com.hub.eval.gate;

import com.hub.core.bo.gate.GateEvidence;
import com.hub.core.contract.gate.AbsoluteThresholdPolicy;
import com.hub.core.contract.gate.GatePolicy;
import com.hub.core.contract.gate.HardBlockerPolicy;
import com.hub.core.contract.gate.RelativeRegressionPolicy;
import com.hub.core.enums.BaselineMissingBehavior;
import com.hub.core.enums.ComparisonOperator;
import com.hub.core.enums.GateStatus;
import com.hub.core.enums.RegressionUnit;
import com.hub.core.vo.gate.GateExecutionResult;
import com.hub.core.vo.gate.GateRuleResult;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 只使用调用者提供的固定观测生成门禁结论。 */
@Component
public class GateDecision {

    /**
     * 根据顺序固定的规则生成总状态与逐条明细。
     *
     * @param project 项目。
     * @param task 候选评测。
     * @param rules 委托给判定器的核心规则。
     * @param current 按规则标识固定的当前观测。
     * @param baseline 按规则标识固定的基线观测，缺失时为空。
     * @param behavior 基线不完整时的处理。
     * @return 确定性的判定结果。
     */
    public GateExecutionResult evaluate(
            String project,
            String task,
            List<GatePolicy> rules,
            Map<String, GateEvidence> current,
            Map<String, GateEvidence> baseline,
            BaselineMissingBehavior behavior) {
        return evaluate(project, task, rules, current, baseline, behavior, Map.of());
    }

    /**
     * 使用足量配对证据降低相对退化的误报，绝对阈值与硬阻断始终生效。
     *
     * @param project 项目。
     * @param task 候选。
     * @param rules 规则。
     * @param current 当前观测。
     * @param baseline 参考观测。
     * @param behavior 缺失策略。
     * @param probabilities 已启用检验的相对规则概率。
     * @return 总判定及冻结证据。
     */
    public GateExecutionResult evaluate(String project, String task, List<GatePolicy> rules,
            Map<String, GateEvidence> current, Map<String, GateEvidence> baseline,
            BaselineMissingBehavior behavior, Map<String, Double> probabilities) {
        var results = rules.stream()
                .map(rule -> evaluateRule(rule, current.get(rule.getRuleId()), baseline, behavior))
                .map(result -> significance(result, probabilities.get(result.getRuleId())))
                .toList();
        var status = GateStatus.PASS;
        for (var result : results) {
            if (result.getStatus() == GateStatus.FAIL) {
                status = GateStatus.FAIL;
                break;
            }
            if (result.getStatus() == GateStatus.WARN) {
                status = GateStatus.WARN;
            }
        }
        return new GateExecutionResult(project, task, status, results);
    }

    /**
     * 按规则类型应用各自的缺失数据策略。
     *
     * @param rule 固定规则。
     * @param evidence 当前观测。
     * @param baseline 基线观测。
     * @param behavior 基线不完整时的处理。
     * @return 逐条结果。
     */
    private GateRuleResult evaluateRule(
            GatePolicy rule,
            GateEvidence evidence,
            Map<String, GateEvidence> baseline,
            BaselineMissingBehavior behavior) {
        BigDecimal current = value(evidence);
        if (rule instanceof HardBlockerPolicy) {
            boolean passed = evidence != null && evidence.getViolations() == 0 && current != null;
            return result(rule, passed ? GateStatus.PASS : GateStatus.FAIL,
                    passed ? "HARD_BLOCKER_PASSED" : "HARD_BLOCKER_VIOLATION", current, null);
        }
        if (rule instanceof AbsoluteThresholdPolicy absolute) {
            if (current == null) {
                return result(rule, GateStatus.FAIL, "CURRENT_METRIC_MISSING", null, null);
            }
            boolean passed = meets(current, absolute.getOperator(), BigDecimal.valueOf(absolute.getThreshold()));
            return result(rule, passed ? GateStatus.PASS : GateStatus.FAIL,
                    passed ? "ABSOLUTE_PASSED" : "ABSOLUTE_THRESHOLD_FAILED", current, null);
        }
        var regression = (RelativeRegressionPolicy) rule;
        BigDecimal reference = baseline == null ? null : value(baseline.get(rule.getRuleId()));
        var unavailable = behavior == BaselineMissingBehavior.BLOCK ? GateStatus.FAIL : GateStatus.WARN;
        if (current == null) {
            return result(rule, unavailable, "CURRENT_METRIC_MISSING", null, reference);
        }
        if (reference == null) {
            return result(rule, unavailable, baseline == null ? "BASELINE_NOT_FOUND" : "BASELINE_METRIC_MISSING",
                    current, null);
        }
        BigDecimal limit = BigDecimal.valueOf(regression.getTolerance());
        if (regression.getUnit() == RegressionUnit.RATIO) {
            if (reference.signum() == 0) {
                return result(rule, unavailable, "BASELINE_ZERO", current, reference);
            }
            limit = limit.multiply(reference.abs());
        }
        var deterioration = regression.getHigherIsBetter() ? reference.subtract(current) : current.subtract(reference);
        boolean passed = deterioration.compareTo(limit) <= 0;
        return result(rule, passed ? GateStatus.PASS : GateStatus.FAIL,
                passed ? "REGRESSION_PASSED" : "REGRESSION_LIMIT_EXCEEDED", current, reference);
    }

    /**
     * 比较原始单位数值。
     *
     * @param measured 当前观测。
     * @param operator 比较运算。
     * @param threshold 绝对阈值。
     * @return 规则是否达标。
     */
    private boolean meets(BigDecimal measured, ComparisonOperator operator, BigDecimal threshold) {
        int comparison = measured.compareTo(threshold);
        return switch (operator) {
            case GTE -> comparison >= 0;
            case LTE -> comparison <= 0;
            case EQ -> comparison == 0;
        };
    }

    /**
     * 读取可能缺失的观测值。
     *
     * @param evidence 固定指标观测。
     * @return 原始单位指标。
     */
    private BigDecimal value(GateEvidence evidence) {
        return evidence == null ? null : evidence.getValue();
    }

    /**
     * 组装可持久化的逐条结论。
     *
     * @param rule 核心规则。
     * @param status 判定状态。
     * @param reason 审计原因码。
     * @param current 本次数值。
     * @param baseline 基线数值。
     * @return 规则结论。
     */
    private GateRuleResult result(
            GatePolicy rule, GateStatus status, String reason, BigDecimal current, BigDecimal baseline) {
        return new GateRuleResult(rule.getRuleId(), rule.getMetric(), status, reason,
                current == null ? null : current.doubleValue(), baseline == null ? null : baseline.doubleValue());
    }

    /**
     * 仅对有有效概率的相对退化降级。
     *
     * @param result 原判定。
     * @param probability 配对概率。
     * @return 审计判定。
     */
    private GateRuleResult significance(GateRuleResult result, Double probability) {
        if (probability == null || !Double.isFinite(probability) || probability < 0 || probability > 1) {
            return result;
        }
        boolean warn = probability >= 0.05 && result.getReason().equals("REGRESSION_LIMIT_EXCEEDED");
        return new GateRuleResult(result.getRuleId(), result.getMetric(), warn ? GateStatus.WARN : result.getStatus(),
                warn ? "REGRESSION_NOT_SIGNIFICANT" : result.getReason(), result.getCurrentValue(),
                result.getBaselineValue(), probability);
    }
}
