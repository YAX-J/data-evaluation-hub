package com.hub.controlplane.converter.dataset;

import com.hub.controlplane.entity.dataset.LeakageMatchEntity;
import com.hub.controlplane.entity.dataset.LeakageScanEntity;
import com.hub.controlplane.entity.dataset.LeakageTrainingProjection;
import com.hub.core.bo.dataset.LeakageVersion;
import com.hub.core.vo.dataset.LeakageMatchVO;
import com.hub.core.vo.dataset.LeakageReportVO;
import java.util.List;
import java.util.Optional;

/** 防泄漏数据库实体与不可变报告契约的转换。 */
public final class LeakageConverter {

    /** 无状态转换器不允许实例化。 */
    private LeakageConverter() {}

    /**
     * 恢复冻结的训练基线元数据。
     *
     * @param values 有序训练版本。
     * @return 核心契约列表。
     */
    public static List<LeakageVersion> training(List<LeakageTrainingProjection> values) {
        return values.stream()
                .map(
                        value ->
                                new LeakageVersion(
                                        value.getDatasetId(),
                                        value.getVersionId(),
                                        value.getContentHash(),
                                        value.getSampleCount()))
                .toList();
    }

    /**
     * 恢复完成时才具有污染率的报告。
     *
     * @param value 数据库查询结果。
     * @return 报告或空。
     */
    public static Optional<LeakageReportVO> report(Optional<LeakageScanEntity> value) {
        return value.map(
                row ->
                        new LeakageReportVO(
                                row.getTaskId(),
                                row.getVersionId(),
                                row.getStatus(),
                                row.getCandidateCount(),
                                row.getScannedCount(),
                                row.getMatchedCount(),
                                row.getCompletedAt() == null
                                        ? null
                                        : (double) row.getMatchedCount() / row.getCandidateCount(),
                                row.getNgramSize(),
                                row.getSimilarityThreshold(),
                                row.getMaxPollutionRate(),
                                row.getBaselineFingerprint(),
                                row.getCreatedAt(),
                                row.getCompletedAt()));
    }

    /**
     * 转换疑似项页，不包含训练正文。
     *
     * @param values 查询页。
     * @return 安全只读视图。
     */
    public static List<LeakageMatchVO> matches(List<LeakageMatchEntity> values) {
        return values.stream()
                .map(
                        row ->
                                new LeakageMatchVO(
                                        row.getId(),
                                        row.getTrainingVersionId(),
                                        row.getTrainingSampleId(),
                                        row.getMethod(),
                                        row.getSimilarity()))
                .toList();
    }

    /**
     * 转换已比较的匹配结果。
     *
     * @param value 匹配契约。
     * @return 数据库实体，归属由调用参数绑定。
     */
    public static LeakageMatchEntity entity(LeakageMatchVO value) {
        return LeakageMatchEntity.builder()
                .id(value.getId())
                .trainingVersionId(value.getTrainingVersionId())
                .trainingSampleId(value.getTrainingSampleId())
                .method(value.getMethod())
                .similarity(value.getSimilarity())
                .build();
    }
}
