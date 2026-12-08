package com.hub.controlplane.converter.dataset;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.controlplane.entity.dataset.DatasetReferenceEntity;
import com.hub.controlplane.entity.dataset.LineageEdgeProjection;
import com.hub.controlplane.entity.dataset.LineageNodeProjection;
import com.hub.controlplane.entity.dataset.SharedDatasetProjection;
import com.hub.controlplane.entity.dataset.SharingRequestEntity;
import com.hub.core.vo.dataset.DatasetReferenceVO;
import com.hub.core.vo.dataset.LineageEdgeVO;
import com.hub.core.vo.dataset.LineageNodeVO;
import com.hub.core.vo.dataset.SharedDatasetVO;
import com.hub.core.vo.dataset.SharingRequestVO;
import java.util.List;
import java.util.Optional;

/** 共享审批、完整血缘及只读引用数据库实体的安全转换。 */
public final class DatasetGovernanceConverter {

    /** 数据库 JSON 标签解析。 */
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 无状态转换器不允许实例化。 */
    private DatasetGovernanceConverter() {}

    /**
     * 恢复安全的 SharedDatasetVO 契约。
     *
     * @param entity 本服务实体。
     * @return 不可变视图。
     */
    public static SharedDatasetVO shared(SharedDatasetProjection entity) {
        return new SharedDatasetVO(
                entity.getDatasetId(),
                entity.getProjectId(),
                entity.getName(),
                entity.getDescription(),
                entity.getModality(),
                entity.getVersionId(),
                entity.getVersion(),
                entity.getSampleCount(),
                entity.getVisibility());
    }

    /**
     * 保留资源不存在语义。
     *
     * @param entity 查询结果。
     * @return 视图或空。
     */
    public static Optional<SharedDatasetVO> shared(Optional<SharedDatasetProjection> entity) {
        return entity.map(DatasetGovernanceConverter::shared);
    }

    /**
     * 恢复安全的 SharingRequestVO 契约。
     *
     * @param entity 本服务实体。
     * @return 不可变视图。
     */
    public static SharingRequestVO request(SharingRequestEntity entity) {
        return new SharingRequestVO(
                entity.getId(),
                entity.getDatasetId(),
                entity.getVersionId(),
                entity.getTargetVisibility(),
                entity.getExpectedVisibility(),
                entity.getStatus(),
                entity.getRequestedBy(),
                entity.getReason(),
                entity.getCreatedAt());
    }

    /**
     * 保留资源不存在语义。
     *
     * @param entity 查询结果。
     * @return 视图或空。
     */
    public static Optional<SharingRequestVO> request(Optional<SharingRequestEntity> entity) {
        return entity.map(DatasetGovernanceConverter::request);
    }

    /**
     * 恢复安全的 DatasetReferenceVO 契约。
     *
     * @param entity 本服务实体。
     * @return 不可变视图。
     */
    public static DatasetReferenceVO reference(DatasetReferenceEntity entity) {
        return new DatasetReferenceVO(
                entity.getId(),
                entity.getSourceProjectId(),
                entity.getSourceDatasetId(),
                entity.getSourceVersionId(),
                entity.getCreatedAt());
    }

    /**
     * 保留资源不存在语义。
     *
     * @param entity 查询结果。
     * @return 视图或空。
     */
    public static Optional<DatasetReferenceVO> reference(Optional<DatasetReferenceEntity> entity) {
        return entity.map(DatasetGovernanceConverter::reference);
    }

    /**
     * 恢复有界或完整图元数据。
     *
     * @param values 查询实体。
     * @return 只读契约列表。
     */
    public static List<SharedDatasetVO> catalog(List<SharedDatasetProjection> values) {
        return values.stream().map(DatasetGovernanceConverter::shared).toList();
    }

    /**
     * 恢复有界或完整图元数据。
     *
     * @param values 查询实体。
     * @return 只读契约列表。
     */
    public static List<SharingRequestVO> requests(List<SharingRequestEntity> values) {
        return values.stream().map(DatasetGovernanceConverter::request).toList();
    }

    /**
     * 恢复有界或完整图元数据。
     *
     * @param values 查询实体。
     * @return 只读契约列表。
     */
    public static List<DatasetReferenceVO> references(List<DatasetReferenceEntity> values) {
        return values.stream().map(DatasetGovernanceConverter::reference).toList();
    }

    /**
     * 恢复有界或完整图元数据。
     *
     * @param values 查询实体。
     * @return 只读契约列表。
     */
    public static List<LineageNodeVO> nodes(List<LineageNodeProjection> values) {
        return values.stream()
                .map(
                        row ->
                                new LineageNodeVO(
                                        row.getVersionId(),
                                        row.getName() + " / " + row.getVersion(),
                                        "VERSION"))
                .toList();
    }

    /**
     * 恢复有界或完整图元数据。
     *
     * @param values 查询实体。
     * @return 只读契约列表。
     */
    public static List<LineageEdgeVO> edges(List<LineageEdgeProjection> values) {
        return values.stream()
                .map(
                        row ->
                                new LineageEdgeVO(
                                        row.getId(),
                                        row.getParentVersionId(),
                                        row.getChildVersionId(),
                                        row.getOperatorVersion(),
                                        row.getRunId(),
                                        tags(row.getErrorTags())))
                .toList();
    }

    /**
     * 读取新增的可选错误归因，旧血缘兼容为空。
     *
     * @param value 数据库 JSON。
     * @return 错误标签列表。
     */
    private static List<String> tags(String value) {
        if (value == null) {
            return List.of();
        }
        try {
            return JSON.readValue(value, new TypeReference<List<String>>() {});
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("血缘归因标签格式无效");
        }
    }
}
