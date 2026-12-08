package com.hub.eval.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.eval.InferenceSampleOutcome;
import com.hub.core.vo.sut.PredictionResult;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证报告附加计量与旧预测断点和缓存结果兼容。 */
class ReportPricingTest {

    /** 测试用预测 JSON 编解码器。 */
    private final ObjectMapper json = new ObjectMapper();

    /** 验证收费尝试后命中缓存只保留历史用量与费用，不重复扣费。 */
    @Test
    void keepsKnownChargesAcrossCachedRetry() {
        var prices = new ReportPricing.Price();
        prices.setInputPerMillion(new BigDecimal("2"));
        prices.setOutputPerMillion(new BigDecimal("5"));
        var properties = new ReportPricing.Properties();
        properties.setPrices(Map.of("sut", prices));
        var calculator = new ReportPricing(properties);
        var first = json.createObjectNode();
        calculator.write(first, json.missingNode(), "sut", outcome(false));
        var retry = json.createObjectNode();
        calculator.write(retry, first, "sut", outcome(true));

        var billing = retry.path("reporting");
        assertEquals(1, billing.path("cacheHit").asInt());
        assertEquals(10, billing.path("billedInputTokens").asInt());
        assertEquals(5, billing.path("billedOutputTokens").asInt());
        assertEquals(0, new BigDecimal("0.000045").compareTo(billing.path("cost").decimalValue()));
    }

    /** 验证旧格式或失败断点不能使未知历史成本变成已知零值。 */
    @Test
    void leavesLegacyRetryChargesUnknown() {
        var calculator = new ReportPricing(new ReportPricing.Properties());
        var retry = json.createObjectNode();
        calculator.write(retry, json.nullNode(), "sut", outcome(true));
        var billing = retry.path("reporting");
        assertTrue(billing.path("billedInputTokens").isNull());
        assertTrue(billing.path("billedOutputTokens").isNull());
        assertTrue(billing.path("cost").isNull());
    }

    /**
     * 创建含供应商用量上报的测试推理结果。
     *
     * @param hit 是否命中缓存。
     * @return 供计量检查的回调结果。
     */
    private InferenceSampleOutcome outcome(boolean hit) {
        var prediction = PredictionResult.builder()
                .sampleId("sample").sutVersion("test").output(Map.of("text", "回答")).latencyMs(10L)
                .inputTokens(10L).outputTokens(5L).trace(List.of()).build();
        return new InferenceSampleOutcome(null, "hash", prediction, null, hit ? 0 : 15, hit);
    }
}
