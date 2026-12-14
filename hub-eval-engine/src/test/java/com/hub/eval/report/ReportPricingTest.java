package com.hub.eval.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        assertFalse(billing.required("sutUsageUnknown").asBoolean());
        assertEquals(10, billing.path("billedInputTokens").asInt());
        assertEquals(5, billing.path("billedOutputTokens").asInt());
        assertEquals(0, new BigDecimal("0.000045").compareTo(billing.path("cost").decimalValue()));
    }

    /** 有单价也不能将不完整的分项当作实际总量，缓存续跑不能补齐历史。 */
    @Test
    void partialUsageStaysUnknownAfterCacheResume() {
        var price = new ReportPricing.Price();
        price.setInputPerMillion(BigDecimal.ONE);
        price.setOutputPerMillion(BigDecimal.ONE);
        var properties = new ReportPricing.Properties();
        properties.setPrices(Map.of("sut", price));
        var calculator = new ReportPricing(properties);
        var partial = PredictionResult.builder().sampleId("s").sutVersion("v")
                .output(Map.of()).trace(List.of()).inputTokens(7L).outputTokens(0L).usageComplete(false).build();
        var first = json.createObjectNode();
        calculator.write(first, json.missingNode(), "sut",
                new InferenceSampleOutcome(null, "hash", partial, null, 7, false));
        var retry = json.createObjectNode();
        calculator.write(retry, first, "sut", new InferenceSampleOutcome(null, "hash", partial, null, 0, true));
        for (var observation : List.of(first, retry)) {
            var billing = observation.required("reporting");
            assertTrue(billing.required("sutUsageUnknown").asBoolean());
            assertTrue(billing.required("billedInputTokens").isNull());
            assertTrue(billing.required("billedOutputTokens").isNull());
            assertTrue(billing.required("cost").isNull());
        }
        var independent = json.createObjectNode();
        calculator.write(independent, json.missingNode(), "sut",
                new InferenceSampleOutcome(null, "hash", partial, null, 0, true));
        assertEquals(0, independent.required("reporting").required("billedInputTokens").longValue());
        assertFalse(independent.required("reporting").required("sutUsageUnknown").booleanValue());
    }

    /** 验证旧格式或失败断点不能使未知历史成本变成已知零值。 */
    @Test
    void leavesLegacyRetryChargesUnknown() {
        var calculator = new ReportPricing(new ReportPricing.Properties());
        var retry = json.createObjectNode();
        calculator.write(retry, json.nullNode(), "sut", outcome(true));
        var billing = retry.path("reporting");
        assertTrue(billing.required("sutUsageUnknown").asBoolean());
        assertTrue(billing.path("billedInputTokens").isNull());
        assertTrue(billing.path("billedOutputTokens").isNull());
        assertTrue(billing.path("cost").isNull());
    }

    /** 首次失败后成功续跑，本次供应商报告的用量不能补齐缺失的历史计量。 */
    @Test
    void flagsUnknownHistoryAcrossSuccessfulRetry() {
        var calculator = new ReportPricing(new ReportPricing.Properties());
        var retry = json.createObjectNode();
        calculator.write(retry, json.nullNode(), "sut", outcome(false));
        var billing = retry.required("reporting");
        assertTrue(billing.required("sutUsageUnknown").asBoolean());
        assertTrue(billing.required("billedInputTokens").isNull());
        assertTrue(billing.required("billedOutputTokens").isNull());

        var cached = json.createObjectNode();
        calculator.write(cached, retry, "sut", outcome(true));
        assertTrue(cached.required("reporting").required("sutUsageUnknown").asBoolean());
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
