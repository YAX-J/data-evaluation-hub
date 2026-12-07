package com.hub.core.vo.dataset;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;
import lombok.Data;

/** 疑似污染样本定位，仅允许本项目读取。 */
@Data
public final class LeakageMatchVO {

    /** 候选样本标识。 */
    private final String id;

    /** 训练版本标识。 */
    private final String trainingVersionId;

    /** 训练样本标识。 */
    private final String trainingSampleId;

    /** EXACT、NGRAM 或向量插件标识。 */
    private final String method;

    /** 相似度。 */
    private final double similarity;

    /**
     * 构建疑似污染样本定位，仅允许本项目读取。
     *
     * @param id 候选样本标识。
     * @param trainingVersionId 训练版本标识。
     * @param trainingSampleId 训练样本标识。
     * @param method EXACT、NGRAM 或向量插件标识。
     * @param similarity 相似度。
     */
    @Builder
    @JsonCreator
    public LeakageMatchVO(
            @JsonProperty("id") String id,
            @JsonProperty("trainingVersionId") String trainingVersionId,
            @JsonProperty("trainingSampleId") String trainingSampleId,
            @JsonProperty("method") String method,
            @JsonProperty("similarity") double similarity) {
        this.id = id;
        this.trainingVersionId = trainingVersionId;
        this.trainingSampleId = trainingSampleId;
        this.method = method;
        this.similarity = similarity;
    }
}
