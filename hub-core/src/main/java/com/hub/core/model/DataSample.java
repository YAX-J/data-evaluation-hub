package com.hub.core.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.util.ContractChecks;
import com.hub.core.util.PayloadSnapshot;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.Data;

/**
 * 统一样本领域模型，保存身份、分区、来源和原始内容；构造时不计算或验证内容指纹。
 */
@Data
public final class DataSample {

    /** 样本标识，用于关联输入和预测结果。 */
    @NotBlank
    private final String sampleId;

    /** 样本的数据模态。 */
    @NotNull
    private final Modality modality;

    /** 样本用途分区，实际隔离检查由业务运行器负责。 */
    @NotNull
    private final DataSplit split;

    /** 样本来源引用列表，不可修改。 */
    @NotNull
    private final List<@NotBlank String> sourceLineage;

    /** 描述样本用途或特征的标签列表。 */
    @NotNull
    private final List<@NotBlank String> tags;

    /** 样本原始内容的深层不可变快照。 */
    @NotNull
    private final Map<String, Object> payload;

    /** 可选内容指纹；为空表示待处理输入，生成和内容匹配验证由业务服务负责。 */
    @Pattern(regexp = "[0-9a-f]{64}")
    private final String contentHash;

    /**
     * 构建统一样本领域模型，检查字段约束并保护不可变性。
     *
     * @param sampleId 样本标识，用于关联输入和预测结果。
     * @param modality 样本的数据模态。
     * @param split 样本用途分区，实际隔离检查由业务运行器负责。
     * @param sourceLineage 样本来源引用列表，不可修改。
     * @param tags 描述样本用途或特征的标签列表。
     * @param payload 待复制、规范化或提取的 JSON 载荷。
     * @param contentHash 可选的已有内容指纹；为空表示待处理输入，仅检查非空指纹的格式。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @Builder
    @JsonCreator
    public DataSample(@JsonProperty("sampleId") String sampleId,
                      @JsonProperty("modality") Modality modality,
                      @JsonProperty("split") DataSplit split,
                      @JsonProperty("sourceLineage") List<String> sourceLineage,
                      @JsonProperty("tags") List<String> tags,
                      @JsonProperty("payload") Map<String, Object> payload,
                      @JsonProperty("contentHash") String contentHash) {
        this.sampleId = ContractChecks.text(sampleId, "sampleId");
        this.modality = ContractChecks.required(modality, "modality");
        this.split = ContractChecks.required(split, "split");
        this.sourceLineage = ContractChecks.strings(sourceLineage, "sourceLineage");
        this.tags = ContractChecks.strings(tags, "tags");
        this.payload = PayloadSnapshot.snapshot(payload);
        this.contentHash = contentHash == null ? null : ContractChecks.hash(contentHash);
    }

    /**
     * 创建尚未生成内容指纹的不可变样本草稿。
     *
     * @param sampleId 样本标识，用于关联输入和预测结果。
     * @param modality 样本的数据模态。
     * @param split 样本用途分区，实际隔离检查由业务运行器负责。
     * @param sourceLineage 样本来源引用列表，不可修改。
     * @param tags 描述样本用途或特征的标签列表。
     * @param payload 待复制、规范化或提取的 JSON 载荷。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    public DataSample(String sampleId, Modality modality, DataSplit split, List<String> sourceLineage,
                      List<String> tags, Map<String, Object> payload) {
        this(sampleId, modality, split, sourceLineage, tags, payload, null);
    }
}
