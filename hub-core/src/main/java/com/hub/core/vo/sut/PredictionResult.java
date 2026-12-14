package com.hub.core.vo.sut;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import com.hub.core.util.PayloadSnapshot;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;

/** 被测对象的预测结果与观测数据；未知耗时和 Token 数保留为空。 */
@Data
public final class PredictionResult {

    /** 样本标识，用于关联输入和预测结果。 */
    @NotBlank
    private final String sampleId;

    /** 固定的被测对象版本，用于复现及缓存绑定。 */
    @NotBlank
    private final String sutVersion;

    /** 被测对象输出的不可变 JSON 对象。 */
    @NotNull
    @ToString.Exclude
    private final Map<String, Object> output;

    /** 端到端延迟，单位毫秒；未知时为空。 */
    @PositiveOrZero
    private final Long latencyMs;

    /** 首个 Token 的响应延迟，单位毫秒；未知时为空。 */
    @PositiveOrZero
    private final Long ttftMs;

    /** 首个 Token 之后的平均生成间隔，不能计算时为空。 */
    @PositiveOrZero
    private final Double tpotMs;

    /** 输入 Token 数；未知时为空，已观测为零时保留零。 */
    @PositiveOrZero
    private final Long inputTokens;

    /** 输出 Token 数；未知时为空，已观测为零时保留零。 */
    @PositiveOrZero
    private final Long outputTokens;

    /** 用量映射是否完整。部分计量只代表已知量，旧适配器未声明时省略此字段。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final Boolean usageComplete;

    /** 中间调用轨迹对象列表，列表及内部对象均不可修改。 */
    @NotNull
    @ToString.Exclude
    private final List<Map<String, Object>> trace;

    /**
     * 构建被测对象的预测结果与观测数据，检查字段约束并保护不可变性。
     *
     * @param sampleId 样本标识，用于关联输入和预测结果。
     * @param sutVersion 固定的被测对象版本，用于复现及缓存绑定。
     * @param output 被测对象输出的不可变 JSON 对象。
     * @param latencyMs 端到端延迟，单位毫秒；未知时为空。
     * @param ttftMs 首个 Token 的响应延迟，单位毫秒；未知时为空。
     * @param inputTokens 输入 Token 数；未知时为空，已观测为零时保留零。
     * @param outputTokens 输出 Token 数；未知时为空，已观测为零时保留零。
     * @param trace 中间调用轨迹列表，构造时进行深层防御性复制。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    public PredictionResult(
            @JsonProperty("sampleId") String sampleId,
            @JsonProperty("sutVersion") String sutVersion,
            @JsonProperty("output") Map<String, Object> output,
            @JsonProperty("latencyMs") Long latencyMs,
            @JsonProperty("ttftMs") Long ttftMs,
            @JsonProperty("inputTokens") Long inputTokens,
            @JsonProperty("outputTokens") Long outputTokens,
            @JsonProperty("trace") List<Map<String, Object>> trace) {
        this(sampleId, sutVersion, output, latencyMs, ttftMs, inputTokens, outputTokens, trace, null);
    }

    /**
     * 创建带流式生成间隔的不可变预测快照。
     *
     * @param sampleId 样本标识。
     * @param sutVersion 固定被测版本。
     * @param output 标准预测。
     * @param latencyMs 端到端毫秒数。
     * @param ttftMs 首 Token 毫秒数。
     * @param inputTokens 输入 Token 数。
     * @param outputTokens 输出 Token 数。
     * @param trace 中间调用轨迹。
     * @param tpotMs 后续 Token 的平均生成间隔。
     */
    public PredictionResult(
            String sampleId,
            String sutVersion,
            Map<String, Object> output,
            Long latencyMs,
            Long ttftMs,
            Long inputTokens,
            Long outputTokens,
            List<Map<String, Object>> trace,
            Double tpotMs) {
        this(sampleId, sutVersion, output, latencyMs, ttftMs, inputTokens, outputTokens, trace, tpotMs, null);
    }

    /**
     * 构造或还原包含用量完整性标记的预测，兼容未提供该标记的缓存。
     *
     * @param sampleId 样本标识。
     * @param sutVersion 固定被测版本。
     * @param output 原始输出。
     * @param latencyMs 端到端耗时毫秒数。
     * @param ttftMs 首 Token 耗时毫秒数。
     * @param inputTokens 已知输入 Token 数。
     * @param outputTokens 已知输出 Token 数。
     * @param trace 调用轨迹。
     * @param tpotMs 后续 Token 的平均生成间隔。
     * @param usageComplete 是否完整计量，未声明时为空。
     * @throws IllegalArgumentException 标记完整却缺少输入或输出计数。
     */
    @Builder
    @JsonCreator
    public PredictionResult(
            @JsonProperty("sampleId") String sampleId,
            @JsonProperty("sutVersion") String sutVersion,
            @JsonProperty("output") Map<String, Object> output,
            @JsonProperty("latencyMs") Long latencyMs,
            @JsonProperty("ttftMs") Long ttftMs,
            @JsonProperty("inputTokens") Long inputTokens,
            @JsonProperty("outputTokens") Long outputTokens,
            @JsonProperty("trace") List<Map<String, Object>> trace,
            @JsonProperty("tpotMs") Double tpotMs,
            @JsonProperty("usageComplete") Boolean usageComplete) {
        this.sampleId = ContractChecks.text(sampleId, "sampleId");
        this.sutVersion = ContractChecks.text(sutVersion, "sutVersion");
        this.output = PayloadSnapshot.snapshot(output);
        this.latencyMs = ContractChecks.optionalCount(latencyMs, "latencyMs");
        this.ttftMs = ContractChecks.optionalCount(ttftMs, "ttftMs");
        if (tpotMs != null && (!Double.isFinite(tpotMs) || tpotMs < 0)) {
            throw new IllegalArgumentException("tpotMs 必须为非负有限值");
        }
        this.tpotMs = tpotMs;
        this.inputTokens = ContractChecks.optionalCount(inputTokens, "inputTokens");
        this.outputTokens = ContractChecks.optionalCount(outputTokens, "outputTokens");
        if (Boolean.TRUE.equals(usageComplete) && (inputTokens == null || outputTokens == null)) {
            throw new IllegalArgumentException("完整用量必须包含输入和输出 Token 数");
        }
        this.usageComplete = usageComplete;
        this.trace = PayloadSnapshot.maps(trace);
    }
}
