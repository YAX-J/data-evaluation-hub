package com.hub.core.bo.eval;

import com.hub.core.model.DataSample;
import com.hub.core.vo.eval.MetricScore;
import com.hub.core.vo.sut.PredictionResult;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 单条样本的执行结果及本次计费。 */
@Data
@AllArgsConstructor
public class InferenceSampleOutcome {

    /** 本次样本。 */
    private DataSample sample;

    /** 重新计算的样本内容指纹。 */
    private String sampleHash;

    /** 成功预测，失败时为空。 */
    private PredictionResult prediction;

    /** 安全错误标识，成功时为空。 */
    private String errorCode;

    /** 本次待结算 Token，命中缓存时为零。 */
    private long billedTokens;

    /** 本条预测是否来自缓存，失败行不记录缓存结论。 */
    private Boolean cacheHit;

    /** 套件的有效归一化评分。 */
    private final Map<String, MetricScore> metrics = new LinkedHashMap<>();

    /** 未得到有效评分的指标及安全原因。 */
    private final Map<String, String> metricFailures = new LinkedHashMap<>();

    /**
     * 用旧工作线程兼容的方式构造未命中或失败的结果。
     *
     * @param sample 输入样本。
     * @param sampleHash 内容指纹。
     * @param prediction 实际预测。
     * @param errorCode 安全错误码。
     * @param billedTokens 计量用量。
     */
    public InferenceSampleOutcome(
            DataSample sample, String sampleHash, PredictionResult prediction, String errorCode, long billedTokens) {
        this(sample, sampleHash, prediction, errorCode, billedTokens, prediction == null ? null : false);
    }
}
