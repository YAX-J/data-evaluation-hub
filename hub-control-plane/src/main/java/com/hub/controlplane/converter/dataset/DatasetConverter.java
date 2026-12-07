package com.hub.controlplane.converter.dataset;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.controlplane.entity.dataset.DatasetDiffProjection;
import com.hub.controlplane.entity.dataset.DatasetEntity;
import com.hub.controlplane.entity.dataset.DatasetRefEntity;
import com.hub.controlplane.entity.dataset.DatasetSampleIndexEntity;
import com.hub.controlplane.entity.dataset.DatasetShardEntity;
import com.hub.controlplane.entity.dataset.DatasetVersionEntity;
import com.hub.core.bo.dataset.DatasetSampleIndex;
import com.hub.core.bo.dataset.DatasetShard;
import com.hub.core.bo.dataset.DatasetVersionRow;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.vo.dataset.DatasetDiffVO;
import com.hub.core.vo.dataset.DatasetRefVO;
import com.hub.core.vo.dataset.DatasetVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 数据库实体与不可变数据集契约的无状态转换，保留样本转换器职责。 */
public final class DatasetConverter {

    /** 无状态转换器不允许实例化。 */
    private DatasetConverter() {}

    /** 仅解析受控的父引用 JSON。 */
    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * 将 DatasetEntity 恢复为不可变契约。
     *
     * @param entity 本服务数据库实体。
     * @return 原有契约载体。
     */
    public static DatasetVO view(DatasetEntity entity) {
        return new DatasetVO(
                entity.getId(),
                entity.getName(),
                entity.getDescription(),
                Modality.valueOf(entity.getModality()),
                entity.getVisibility(),
                entity.getLatestVersion(),
                entity.getLatestSamples(),
                entity.getUpdatedAt());
    }

    /**
     * 将 DatasetVersionEntity 恢复为不可变契约。
     *
     * @param entity 本服务数据库实体。
     * @return 原有契约载体。
     */
    public static DatasetVersionRow row(DatasetVersionEntity entity) {
        try {
            var parents = JSON.readValue(entity.getParents(), new TypeReference<List<String>>() {});
            var view =
                    new DatasetVersionVO(
                            entity.getId(),
                            entity.getVersion(),
                            entity.getContentHash(),
                            entity.getStatus(),
                            entity.getSampleCount(),
                            Map.of(
                                    "TRAIN",
                                    entity.getTrainCount(),
                                    "EVAL",
                                    entity.getEvalCount(),
                                    "GOLD",
                                    entity.getGoldCount()),
                            parents,
                            entity.getCreatedAt(),
                            entity.getPrivacyStatus(),
                            entity.getLeakageStatus(),
                            entity.isImportComplete(),
                            entity.getImportTaskId());

            return new DatasetVersionRow(
                    view,
                    entity.getProjectId(),
                    entity.getDatasetId(),
                    Modality.valueOf(entity.getModality()),
                    entity.getImportTaskId(),
                    entity.getStorageUri());
        } catch (IOException exception) {
            throw new IllegalStateException("版本父引用无法恢复", exception);
        }
    }

    /**
     * 将 DatasetShardEntity 恢复为不可变契约。
     *
     * @param entity 本服务数据库实体。
     * @return 原有契约载体。
     */
    public static DatasetShard shard(DatasetShardEntity entity) {
        return new DatasetShard(
                entity.getIndex(),
                entity.getObjectKey(),
                entity.getObjectVersionId(),
                entity.getSampleCount(),
                entity.getStorageBytes());
    }

    /**
     * 保留不存在语义。
     *
     * @param entity 查询结果。
     * @return 契约或空。
     */
    public static Optional<DatasetVO> view(Optional<DatasetEntity> entity) {
        return entity.map(DatasetConverter::view);
    }

    /**
     * 保留不存在语义。
     *
     * @param entity 查询结果。
     * @return 契约或空。
     */
    public static Optional<DatasetVersionRow> row(Optional<DatasetVersionEntity> entity) {
        return entity.map(DatasetConverter::row);
    }

    /**
     * 转换有界查询页。
     *
     * @param values 数据库实体页。
     * @return 原有只读契约。
     */
    public static List<DatasetVO> views(List<DatasetEntity> values) {
        return values.stream().map(DatasetConverter::view).toList();
    }

    /**
     * 转换有界查询页。
     *
     * @param values 数据库实体页。
     * @return 原有只读契约。
     */
    public static List<DatasetVersionVO> versions(List<DatasetVersionEntity> values) {
        return values.stream().map(value -> row(value).getView()).toList();
    }

    /**
     * 转换有界查询页。
     *
     * @param values 数据库实体页。
     * @return 原有只读契约。
     */
    public static List<DatasetShard> shards(List<DatasetShardEntity> values) {
        return values.stream().map(DatasetConverter::shard).toList();
    }

    /**
     * 转换有界查询页。
     *
     * @param values 数据库实体页。
     * @return 原有只读契约。
     */
    public static List<DatasetSampleIndex> samples(List<DatasetSampleIndexEntity> values) {
        return values.stream()
                .map(
                        value ->
                                new DatasetSampleIndex(
                                        value.getSampleId(),
                                        value.getOrdinal(),
                                        DataSplit.valueOf(value.getSplit()),
                                        value.getContentHash(),
                                        value.getShardIndex(),
                                        value.getRowIndex()))
                .toList();
    }

    /**
     * 转换有界查询页。
     *
     * @param values 数据库实体页。
     * @return 原有只读契约。
     */
    public static List<DatasetRefVO> refs(List<DatasetRefEntity> values) {
        return values.stream()
                .map(
                        value ->
                                new DatasetRefVO(
                                        value.getName(), value.getKind(), value.getVersionId()))
                .toList();
    }

    /**
     * 转换数据库聚合差异。
     *
     * @param value 聚合结果。
     * @return 只读差异。
     */
    public static DatasetDiffVO diff(DatasetDiffProjection value) {
        return new DatasetDiffVO(
                value.getAdded(), value.getRemoved(), value.getChanged(), value.getUnchanged());
    }
}
