package com.hub.core.vo.dataset;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.OffsetDateTime;
import lombok.Builder;
import lombok.Data;

/** 持久化扫描报告，不携带任何样本正文。 */
@Data
public final class LeakageReportVO {

    /** 扫描任务标识。 */
    private final String taskId;

    /** 候选版本标识。 */
    private final String versionId;

    /** PENDING、PASSED 或 FAILED。 */
    private final String status;

    /** 候选评测样本数。 */
    private final long candidateCount;

    /** 已完整比较的候选数。 */
    private final long scannedCount;

    /** 去重后的疑似污染样本数。 */
    private final long matchedCount;

    /** 完成后计算的污染率，未完成为 null。 */
    private final Double pollutionRate;

    /** 字符 n-gram 大小。 */
    private final int ngramSize;

    /** 近重复判定阈值。 */
    private final double similarityThreshold;

    /** 允许污染率上界。 */
    private final double maxPollutionRate;

    /** 已冻结训练基线指纹。 */
    private final String baselineFingerprint;

    /** 提交时间。 */
    private final OffsetDateTime createdAt;

    /** 完成时间，未完成为 null。 */
    private final OffsetDateTime completedAt;

    /**
     * 构建持久化扫描报告，不携带任何样本正文。
     *
     * @param taskId 扫描任务标识。
     * @param versionId 候选版本标识。
     * @param status PENDING、PASSED 或 FAILED。
     * @param candidateCount 候选评测样本数。
     * @param scannedCount 已完整比较的候选数。
     * @param matchedCount 去重后的疑似污染样本数。
     * @param pollutionRate 完成后计算的污染率，未完成为 null。
     * @param ngramSize 字符 n-gram 大小。
     * @param similarityThreshold 近重复判定阈值。
     * @param maxPollutionRate 允许污染率上界。
     * @param baselineFingerprint 已冻结训练基线指纹。
     * @param createdAt 提交时间。
     * @param completedAt 完成时间，未完成为 null。
     */
    @Builder
    @JsonCreator
    public LeakageReportVO(
            @JsonProperty("taskId") String taskId,
            @JsonProperty("versionId") String versionId,
            @JsonProperty("status") String status,
            @JsonProperty("candidateCount") long candidateCount,
            @JsonProperty("scannedCount") long scannedCount,
            @JsonProperty("matchedCount") long matchedCount,
            @JsonProperty("pollutionRate") Double pollutionRate,
            @JsonProperty("ngramSize") int ngramSize,
            @JsonProperty("similarityThreshold") double similarityThreshold,
            @JsonProperty("maxPollutionRate") double maxPollutionRate,
            @JsonProperty("baselineFingerprint") String baselineFingerprint,
            @JsonProperty("createdAt") OffsetDateTime createdAt,
            @JsonProperty("completedAt") OffsetDateTime completedAt) {
        this.taskId = taskId;
        this.versionId = versionId;
        this.status = status;
        this.candidateCount = candidateCount;
        this.scannedCount = scannedCount;
        this.matchedCount = matchedCount;
        this.pollutionRate = pollutionRate;
        this.ngramSize = ngramSize;
        this.similarityThreshold = similarityThreshold;
        this.maxPollutionRate = maxPollutionRate;
        this.baselineFingerprint = baselineFingerprint;
        this.createdAt = createdAt;
        this.completedAt = completedAt;
    }
}
