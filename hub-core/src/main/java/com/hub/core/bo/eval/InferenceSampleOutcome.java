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

    /** 套件的有效归一化评分。 */
    private final Map<String, MetricScore> metrics = new LinkedHashMap<>();

    /** 未得到有效评分的指标及安全原因。 */
    private final Map<String, String> metricFailures = new LinkedHashMap<>();
}
