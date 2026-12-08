package com.hub.core.vo.dataset;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.Data;

/** 数据集版本视图；草稿指纹可为空，发布后保持冻结。 */
@Data
public final class DatasetVersionVO {

    /** 版本标识。 */
    @NotBlank
    private final String id;

    /** 版本名称。 */
    @NotBlank
    private final String version;

    /** 发布时固定的内容摘要，草稿可为空。 */
    private final String contentHash;

    /** DRAFT 或 PUBLISHED。 */
    @NotBlank
    private final String status;

    /** 实际样本数。 */
    @PositiveOrZero
    private final long sampleCount;

    /** 各分区样本数。 */
    @NotNull
    private final Map<String, Long> splits;

    /** 父版本引用。 */
    @NotNull
    private final List<String> parentVersionIds;

    /** 创建时间。 */
    @NotNull
    private final OffsetDateTime createdAt;

    /** 隐私复核状态。 */
    @NotBlank
    private final String privacyStatus;

    /** 防泄漏复核状态。 */
    @NotBlank
    private final String leakageStatus;

    /** 导入完整结束后才允许审核和发布。 */
    private final boolean importComplete;

    /** 绑定的导入任务，支持页面刷新后继续查看实际任务。 */
    private final String importTaskId;

    /** 版本已绑定的隐私证据摘要；没有真实证据时为空。 */
    private final PrivacyEvidenceVO privacyEvidence;

    /**
     * 创建只读版本视图；只检查字段并复制集合，发布与审核规则由控制面执行。
     *
     * @param id 版本标识。
     * @param version 版本名称。
     * @param contentHash 已确定的摘要，未完成草稿可为空。
     * @param status 持久化状态。
     * @param sampleCount 实际样本数。
     * @param splits 分区计数。
     * @param parentVersionIds 父版本引用。
     * @param createdAt 创建时间。
     * @param privacyStatus 隐私审核状态。
     * @param leakageStatus 防泄漏审核状态。
     * @param importComplete 是否导入完成。
     * @param importTaskId 导入任务，历史版本可为空。
     * @param privacyEvidence 隐私证据摘要，缺失时为表示无证据的空引用。
     */
    @JsonCreator
    @Builder(toBuilder = true)
    public DatasetVersionVO(
            @JsonProperty("id") String id,
            @JsonProperty("version") String version,
            @JsonProperty("contentHash") String contentHash,
            @JsonProperty("status") String status,
            @JsonProperty("sampleCount") long sampleCount,
            @JsonProperty("splits") Map<String, Long> splits,
            @JsonProperty("parentVersionIds") List<String> parentVersionIds,
            @JsonProperty("createdAt") OffsetDateTime createdAt,
            @JsonProperty("privacyStatus") String privacyStatus,
            @JsonProperty("leakageStatus") String leakageStatus,
            @JsonProperty("importComplete") boolean importComplete,
            @JsonProperty("importTaskId") String importTaskId,
            @JsonProperty("privacyEvidence") PrivacyEvidenceVO privacyEvidence) {
        this.id = ContractChecks.text(id, "id");
        this.version = ContractChecks.text(version, "version");
        this.contentHash = contentHash == null ? null : ContractChecks.hash(contentHash);
        this.status = ContractChecks.text(status, "status");
        this.sampleCount = ContractChecks.nonNegative(sampleCount, "sampleCount");
        ContractChecks.required(splits, "splits")
                .forEach(
                        (split, count) -> {
                            ContractChecks.text(split, "split");
                            ContractChecks.nonNegative(
                                    ContractChecks.required(count, "split count"), "split count");
                        });
        this.splits = Map.copyOf(splits);
        this.parentVersionIds = ContractChecks.strings(parentVersionIds, "parentVersionIds");
        this.createdAt = ContractChecks.required(createdAt, "createdAt");
        this.privacyStatus = ContractChecks.text(privacyStatus, "privacyStatus");
        this.leakageStatus = ContractChecks.text(leakageStatus, "leakageStatus");
        this.importComplete = importComplete;
        this.importTaskId = importTaskId;
        this.privacyEvidence = privacyEvidence;
    }
}
