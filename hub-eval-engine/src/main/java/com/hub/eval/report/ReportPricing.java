package com.hub.eval.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.util.Map;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/** 为新预测冻结真实计费用量与可选的部署单价。 */
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(ReportPricing.Properties.class)
public class ReportPricing {

    /** 部署者提供的价格和币种。 */
    private final Properties properties;

    /**
     * 将计费观测补入兼容旧读取方的预测 JSON 对象。
     *
     * @param prediction 标准预测对象。
     * @param prior 先前代次的预测对象。
     * @param target 固定被测版本。
     * @param outcome 当前执行结果。
     */
    public void write(ObjectNode prediction, JsonNode prior, String target, InferenceSampleOutcome outcome) {
        var usage = prediction.putObject("reporting");
        boolean hit = Boolean.TRUE.equals(outcome.getCacheHit());
        usage.put("cacheHit", hit ? 1 : 0);
        var original = outcome.getPrediction();
        Long input = hit ? Long.valueOf(0) : original.getInputTokens();
        Long output = hit ? Long.valueOf(0) : original.getOutputTokens();
        // 部分观测只用于预算扣减。报告不能把已知下限当作总量，纯缓存命中仍为零增量。
        if (!hit && Boolean.FALSE.equals(original.getUsageComplete())) {
            input = null;
            output = null;
        }
        BigDecimal cost = cost(target, input, output, hit);
        var previous = prior.path("reporting");
        // 裁判单价和被测版本单价独立，真实 Token 单列，不套用被测模型价格。
        usage.put("judgeTokens", Math.addExact(previous.path("judgeTokens").asLong(), outcome.getJudgeTokens()));
        usage.put("unmeteredJudgments", previous.path("unmeteredJudgments").asLong() + outcome.getUnmeteredJudgments());
        if (!prior.isMissingNode()) {
            input = add(input, previous.path("billedInputTokens"));
            output = add(output, previous.path("billedOutputTokens"));
            if (cost != null && previous.path("cost").isNumber()
                    && properties.getCurrency().equals(previous.path("currency").asText())) {
                cost = cost.add(previous.get("cost").decimalValue());
            } else {
                cost = null;
            }
        }
        // 失败或旧版断点可能没有历史用量，即使本次有完整计量，累计值仍须标记未知。
        usage.put("sutUsageUnknown", previous.path("sutUsageUnknown").asBoolean() || input == null || output == null);
        usage.put("billedInputTokens", input);
        usage.put("billedOutputTokens", output);
        usage.put("cost", cost);
        if (cost != null) {
            usage.put("currency", properties.getCurrency());
        }
    }

    /**
     * 计算本次已知调用费用。
     *
     * @param target 被测版本。
     * @param input 实际输入 Token。
     * @param output 实际输出 Token。
     * @param hit 是否缓存命中。
     * @return 可确认的成本。
     */
    private BigDecimal cost(String target, Long input, Long output, boolean hit) {
        if (hit) {
            return BigDecimal.ZERO;
        }
        var price = properties.getPrices().get(target);
        if (price == null || price.getInputPerMillion() == null || price.getOutputPerMillion() == null
                || input == null || output == null) {
            return null;
        }
        return price.getInputPerMillion().multiply(BigDecimal.valueOf(input))
                .add(price.getOutputPerMillion().multiply(BigDecimal.valueOf(output))).movePointLeft(6);
    }

    /**
     * 只在每代用量已知时累计。
     *
     * @param current 当次观测。
     * @param previous 上次累计观测。
     * @return 确定的累计用量。
     */
    private Long add(Long current, JsonNode previous) {
        return current != null && previous.isIntegralNumber() && previous.canConvertToLong()
                ? Math.addExact(current, previous.longValue()) : null;
    }

    /** 报告部署定价。 */
    @Data
    @Validated
    @ConfigurationProperties("hub.reporting")
    public static class Properties {

        /** 币种采用 ISO 4217 代码。 */
        @Pattern(regexp = "[A-Z]{3}")
        private String currency = "USD";

        /** 被测登记标识到明确价格的映射。 */
        @Valid
        private Map<String, Price> prices = Map.of();
    }

    /** 单个固定版本的可选 Token 计价。 */
    @Data
    public static class Price {

        /** 每百万输入 Token 单价。 */
        @DecimalMin("0")
        private BigDecimal inputPerMillion;

        /** 每百万输出 Token 单价。 */
        @DecimalMin("0")
        private BigDecimal outputPerMillion;
    }
}
