package com.hub.controlplane.mapper.dataset;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.bo.dataset.DatasetSampleIndex;
import com.hub.core.bo.dataset.DatasetShard;
import com.hub.core.bo.dataset.DatasetVersionRow;
import com.hub.core.dto.dataset.DatasetImportRequest;
import com.hub.core.dto.dataset.DatasetReviewRequest;
import com.hub.core.dto.dataset.DatasetWriteRequest;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.vo.dataset.DatasetDiffVO;
import com.hub.core.vo.dataset.DatasetRefVO;
import com.hub.core.vo.dataset.DatasetVO;
import com.hub.core.vo.dataset.DatasetVersionVO;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Repository;

/** 控制面数据集元数据与轻量样本目录；不跨服务访问任何业务表。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class DatasetMapper {

    /** 数据集概要，最新版本由实际持久化记录决定。 */
    private static final String DATASET_SELECT =
            """
                SELECT d.*,v.version AS latest_version,coalesce(v.sample_count,0) AS latest_samples
                FROM datasets d LEFT JOIN LATERAL (
                    SELECT version,sample_count FROM dataset_versions WHERE project_id=d.project_id
                        AND dataset_id=d.dataset_id ORDER BY created_at DESC,version_id DESC LIMIT 1
                ) v ON true
                \
                """;

    /** 版本视图与有序父血缘。 */
    private static final String VERSION_SELECT =
            """
                SELECT v.*,d.modality,coalesce((SELECT json_agg(parent_version_id ORDER BY parent_version_id)
                    FROM lineage_edges WHERE project_id=v.project_id AND child_version_id=v.version_id),'[]') AS parents
                FROM dataset_versions v JOIN datasets d ON d.project_id=v.project_id AND d.dataset_id=v.dataset_id
                \
                """;

    /** 控制面连接。 */
    private final JdbcTemplate jdbc;

    /** 恢复 JSON 父引用。 */
    private final ObjectMapper json;

    /**
     * 在提交分片前批量定位与已有目录冲突的精确行号。
     *
     * @param project 项目。
     * @param version 版本。
     * @param samples 当前有界分片。
     * @return 首个重复样本的逻辑行号，未重复时为零。
     */
    public long duplicateLine(
            String project,
            String version,
            List<DatasetSampleIndex> samples) {
        var arguments = new ArrayList<Object>();
        arguments.add(project);
        arguments.add(version);
        samples.forEach(sample -> arguments.add(sample.getSampleId()));
        var placeholders = String.join(",", Collections.nCopies(samples.size(), "?"));
        var existing =
                jdbc.queryForList(
                        """
                            SELECT sample_id
                            FROM dataset_sample_index
                            WHERE project_id=?
                            AND version_id=?
                            AND sample_id IN (\
                            """
                                + placeholders
                                + ")",
                        String.class,
                        arguments.toArray());

        return samples.stream()
                .filter(sample -> existing.contains(sample.getSampleId()))
                .mapToLong(sample -> sample.getOrdinal() + 1)
                .findFirst()
                .orElse(0);
    }

    /**
     * 创建默认私有资产。
     *
     * @param project 项目。
     * @param id 数据集标识。
     * @param request 元数据。
     */
    public void insert(
            String project,
            String id,
            DatasetWriteRequest request) {
        jdbc.update(
                """
                    INSERT INTO datasets(dataset_id,project_id,name,description,modality)
                    VALUES (?,?,?,?,?)\
                    """,
                id,
                project,
                request.getName(),
                request.getDescription(),
                request.getModality().name());
    }

    /**
     * 查找项目内数据集。
     *
     * @param project 项目。
     * @param id 数据集。
     * @return 元数据或空。
     */
    public Optional<DatasetVO> find(String project, String id) {
        return jdbc
                .query(
                        DATASET_SELECT + " WHERE d.project_id=? AND d.dataset_id=?",
                        this::dataset,
                        project,
                        id)
                .stream()
                .findFirst();
    }

    /**
     * 按名称稳定分页。
     *
     * @param project 项目。
     * @param query 名称关键词。
     * @param limit 页大小。
     * @param offset 偏移。
     * @return 当前页。
     */
    public List<DatasetVO> list(
            String project,
            String query,
            int limit,
            long offset) {
        return jdbc.query(
                DATASET_SELECT
                        + " WHERE d.project_id=? AND position(lower(?) in lower(d.name))>0 ORDER BY d.updated_at DESC,d.dataset_id LIMIT ? OFFSET ?",
                this::dataset,
                project,
                query,
                limit,
                offset);
    }

    /**
     * 统计同条件资产。
     *
     * @param project 项目。
     * @param query 名称关键词。
     * @return 总数。
     */
    public long count(String project, String query) {
        return jdbc.queryForObject(
                """
                    SELECT count(*)
                    FROM datasets
                    WHERE project_id=?
                    AND position(lower(?) in lower(name))>0\
                    """,
                Long.class,
                project,
                query);
    }

    /**
     * 创建真实导入草稿。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param id 新版本。
     * @param task 绑定任务。
     * @param request 导入选项。
     * @param schema 规范化 Schema 声明。
     */
    public void draft(
            String project,
            String dataset,
            String id,
            String task,
            DatasetImportRequest request,
            String schema) {
        jdbc.update(
                """
                    INSERT INTO dataset_versions(version_id,project_id,dataset_id,version,schema_json,import_task_id)
                    VALUES (?,?,?,?,?::jsonb,?)
                    \
                    """,
                id,
                project,
                dataset,
                request.getVersion(),
                schema,
                task);

        if (request.getParentVersionId() != null) {
            jdbc.update(
                    """
                        INSERT INTO lineage_edges(edge_id,project_id,parent_version_id,child_version_id,operator_version,run_id)
                        VALUES (?,?,?,?,'import@1',?)
                        \
                        """,
                    UUID.randomUUID().toString(),
                    project,
                    request.getParentVersionId(),
                    id,
                    task);
        }
        touch(project, dataset);
    }

    /**
     * 按三重归属读取版本。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param id 版本。
     * @param lock 是否锁版本。
     * @return 当前版本。
     */
    public Optional<DatasetVersionRow> version(
            String project,
            String dataset,
            String id,
            boolean lock) {
        return jdbc
                .query(
                        VERSION_SELECT
                                + " WHERE v.project_id=? AND v.dataset_id=? AND v.version_id=?"
                                + (lock ? " FOR UPDATE OF v" : ""),
                        this::versionRow,
                        project,
                        dataset,
                        id)
                .stream()
                .findFirst();
    }

    /**
     * 分页查询真实版本。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param limit 页大小。
     * @param offset 偏移。
     * @return 当前页。
     */
    public List<DatasetVersionVO> versions(
            String project,
            String dataset,
            int limit,
            long offset) {
        return jdbc
                .query(
                        VERSION_SELECT
                                + " WHERE v.project_id=? AND v.dataset_id=? ORDER BY v.created_at DESC,v.version_id DESC LIMIT ? OFFSET ?",
                        this::versionRow,
                        project,
                        dataset,
                        limit,
                        offset)
                .stream()
                .map(DatasetVersionRow::getView)
                .toList();
    }

    /**
     * 统计版本数。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @return 总数。
     */
    public long versionCount(String project, String dataset) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM dataset_versions WHERE project_id=? AND dataset_id=?",
                Long.class,
                project,
                dataset);
    }

    /**
     * 在已验证租约的事务内提交一个有界分片和样本目录。
     *
     * @param project 项目。
     * @param version 版本。
     * @param shard 真实对象定位。
     * @param samples 最多一千条的样本目录。
     */
    public void append(
            String project,
            String version,
            DatasetShard shard,
            List<DatasetSampleIndex> samples) {
        jdbc.update(
                """
                    INSERT INTO dataset_shards(project_id,version_id,shard_index,object_key,object_version_id,sample_count,storage_bytes)
                    VALUES (?,?,?,?,?,?,?)
                    \
                    """,
                project,
                version,
                shard.getIndex(),
                shard.getObjectKey(),
                shard.getObjectVersionId(),
                shard.getSampleCount(),
                shard.getStorageBytes());
        jdbc.batchUpdate(
                """
                    INSERT INTO dataset_sample_index(project_id,version_id,sample_id,ordinal,split,content_hash,shard_index,row_index)
                    VALUES (?,?,?,?,?,?,?,?)
                    \
                    """,
                samples,
                1000,
                (statement, sample) -> {
                    statement.setString(1, project);
                    statement.setString(2, version);
                    statement.setString(3, sample.getSampleId());
                    statement.setLong(4, sample.getOrdinal());
                    statement.setString(5, sample.getSplit().name());
                    statement.setString(6, sample.getContentHash());
                    statement.setInt(7, shard.getIndex());
                    statement.setInt(8, sample.getRowIndex());
                });
        jdbc.update(
                """
                    UPDATE dataset_versions SET sample_count=sample_count+?,train_count=train_count+?,
                        eval_count=eval_count+?,gold_count=gold_count+? WHERE project_id=? AND version_id=?
                    \
                    """,
                samples.size(),
                samples.stream().filter(sample -> sample.getSplit() == DataSplit.TRAIN).count(),
                samples.stream().filter(sample -> sample.getSplit() == DataSplit.EVAL).count(),
                samples.stream().filter(sample -> sample.getSplit() == DataSplit.GOLD).count(),
                project,
                version);
    }

    /**
     * 获取已提交分片清单。
     *
     * @param project 项目。
     * @param version 版本。
     * @return 有序分片。
     */
    public List<DatasetShard> shards(String project, String version) {
        return jdbc.query(
                """
                    SELECT *
                    FROM dataset_shards
                    WHERE project_id=?
                    AND version_id=?
                    ORDER BY shard_index\
                    """,
                this::shardRow,
                project,
                version);
    }

    /**
     * 读取分页定位，不把全部数据集载荷载入内存。
     *
     * @param project 项目。
     * @param version 版本。
     * @param limit 页大小。
     * @param offset 偏移。
     * @return 样本目录页。
     */
    public List<DatasetSampleIndex> samples(
            String project,
            String version,
            int limit,
            long offset) {
        return jdbc.query(
                """
                    SELECT *
                    FROM dataset_sample_index
                    WHERE project_id=?
                    AND version_id=?
                    ORDER BY ordinal
                    LIMIT ?
                    OFFSET ?\
                    """,
                (result, index) ->
                        new DatasetSampleIndex(
                                result.getString("sample_id"),
                                result.getLong("ordinal"),
                                DataSplit.valueOf(result.getString("split")),
                                result.getString("content_hash"),
                                result.getInt("shard_index"),
                                result.getInt("row_index")),
                project,
                version,
                limit,
                offset);
    }

    /**
     * 流式遍历完整目录计算版本指纹，不受分页截断影响。
     *
     * @param project 项目。
     * @param version 版本。
     * @param consumer 接收稳定排序的标识、分区与内容摘要。
     */
    public void fingerprintRows(
            String project,
            String version,
            Consumer<String> consumer) {
        jdbc.query(
                connection -> {
                    var statement =
                            connection.prepareStatement(
                                    """
                                        SELECT sample_id,split,content_hash FROM dataset_sample_index
                                        WHERE project_id=? AND version_id=? ORDER BY sample_id COLLATE \"C\"
                                        \
                                        """);
                    statement.setString(1, project);
                    statement.setString(2, version);
                    statement.setFetchSize(500);

                    return statement;
                },
                (RowCallbackHandler)
                        result -> {
                            var id = result.getString("sample_id");
                            consumer.accept(
                                    id.length()
                                            + ":"
                                            + id
                                            + ":"
                                            + result.getString("split")
                                            + ":"
                                            + result.getString("content_hash")
                                            + "\n");
                        });
    }

    /**
     * 导入完成时保存实际清单与指纹，保持待人工复核状态。
     *
     * @param project 项目。
     * @param version 版本。
     * @param hash 内容摘要。
     * @param uri 实际清单定位。
     */
    public void imported(
            String project,
            String version,
            String hash,
            String uri) {
        jdbc.update(
                """
                    UPDATE dataset_versions
                    SET import_complete=true,content_hash=?,storage_uri=?
                    WHERE project_id=?
                    AND version_id=?\
                    """,
                hash,
                uri,
                project,
                version);
    }

    /**
     * 保存真实人工复核结论与不可修改的审核记录。
     *
     * @param project 项目。
     * @param version 版本。
     * @param subject 审核管理员。
     * @param request 复核结论。
     */
    public void review(
            String project,
            String version,
            String subject,
            DatasetReviewRequest request) {
        jdbc.update(
                """
                    INSERT INTO dataset_reviews(review_id,project_id,version_id,reviewed_by,privacy_passed,leakage_passed,reason)
                    VALUES (?,?,?,?,?,?,?)
                    \
                    """,
                UUID.randomUUID().toString(),
                project,
                version,
                subject,
                request.getPrivacyPassed(),
                request.getLeakagePassed(),
                request.getReason());
        jdbc.update(
                """
                    UPDATE dataset_versions
                    SET privacy_status=?,leakage_status=?
                    WHERE project_id=?
                    AND version_id=?\
                    """,
                request.getPrivacyPassed() ? "PASSED" : "FAILED",
                request.getLeakagePassed() ? "PASSED" : "FAILED",
                project,
                version);
    }

    /**
     * 发布已完成审核的快照，由数据库继续保护不可变性。
     *
     * @param project 项目。
     * @param version 版本。
     * @param hash 重新计算的内容摘要。
     */
    public void publish(
            String project,
            String version,
            String hash) {
        jdbc.update(
                """
                    UPDATE dataset_versions
                    SET status='PUBLISHED',content_hash=?,published_at=now()
                    WHERE project_id=?
                    AND version_id=?\
                    """,
                hash,
                project,
                version);
    }

    /**
     * 计算完整样本级差异。
     *
     * @param project 项目。
     * @param from 旧版本。
     * @param to 新版本。
     * @return 新增、删除、改变与不变计数。
     */
    public DatasetDiffVO diff(
            String project,
            String from,
            String to) {
        return jdbc.queryForObject(
                """
                    SELECT count(*) FILTER (WHERE a.sample_id IS NULL) AS added,
                        count(*) FILTER (WHERE b.sample_id IS NULL) AS removed,
                        count(*) FILTER (WHERE a.sample_id IS NOT NULL AND b.sample_id IS NOT NULL
                            AND (a.content_hash,a.split) IS DISTINCT FROM (b.content_hash,b.split)) AS changed,
                        count(*) FILTER (WHERE a.sample_id IS NOT NULL AND b.sample_id IS NOT NULL
                            AND (a.content_hash,a.split) IS NOT DISTINCT FROM (b.content_hash,b.split)) AS unchanged
                    FROM (SELECT * FROM dataset_sample_index WHERE project_id=? AND version_id=?) a
                    FULL JOIN (SELECT * FROM dataset_sample_index WHERE project_id=? AND version_id=?) b USING (sample_id)
                    \
                    """,
                (result, index) ->
                        new DatasetDiffVO(
                                result.getLong("added"),
                                result.getLong("removed"),
                                result.getLong("changed"),
                                result.getLong("unchanged")),
                project,
                from,
                project,
                to);
    }

    /**
     * 读取本数据集引用。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @return 分支与标签。
     */
    public List<DatasetRefVO> refs(String project, String dataset) {
        return jdbc.query(
                """
                    SELECT *
                    FROM dataset_refs
                    WHERE project_id=?
                    AND dataset_id=?
                    ORDER BY kind,name\
                    """,
                (result, index) ->
                        new DatasetRefVO(
                                result.getString("name"),
                                result.getString("kind"),
                                result.getString("version_id")),
                project,
                dataset);
    }

    /**
     * 创建或移动已经校验的引用，标签不可改指向由数据库再次保证。
     *
     * @param project 项目。
     * @param dataset 数据集。
     * @param kind 引用类型。
     * @param name 引用名称。
     * @param version 目标版本。
     * @param exists 是否移动已有分支。
     */
    public void ref(
            String project,
            String dataset,
            String kind,
            String name,
            String version,
            boolean exists) {
        if (exists) {
            jdbc.update(
                    """
                        UPDATE dataset_refs
                        SET version_id=?
                        WHERE project_id=?
                        AND dataset_id=?
                        AND kind=?
                        AND name=?\
                        """,
                    version,
                    project,
                    dataset,
                    kind,
                    name);
        } else {
            jdbc.update(
                    """
                        INSERT INTO dataset_refs(project_id,dataset_id,kind,name,version_id)
                        VALUES (?,?,?,?,?)\
                        """,
                    project,
                    dataset,
                    kind,
                    name,
                    version);
        }
    }

    /**
     * 更新数据集活动时间。
     *
     * @param project 项目。
     * @param dataset 数据集。
     */
    public void touch(String project, String dataset) {
        jdbc.update(
                "UPDATE datasets SET updated_at=now() WHERE project_id=? AND dataset_id=?",
                project,
                dataset);
    }

    /**
     * 恢复概要。
     *
     * @param result 结果行。
     * @param index 行序号。
     * @return 元数据。
     * @throws SQLException 读取失败。
     */
    private DatasetVO dataset(ResultSet result, int index) throws SQLException {
        return new DatasetVO(
                result.getString("dataset_id"),
                result.getString("name"),
                result.getString("description"),
                Modality.valueOf(result.getString("modality")),
                result.getString("visibility"),
                result.getString("latest_version"),
                result.getLong("latest_samples"),
                result.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 恢复版本与父血缘。
     *
     * @param result 结果行。
     * @param index 行序号。
     * @return 受控版本载体。
     * @throws SQLException 读取失败。
     */
    private DatasetVersionRow versionRow(ResultSet result, int index) throws SQLException {
        try {
            var parents =
                    json.readValue(
                            result.getString("parents"), new TypeReference<List<String>>() {});
            var view =
                    new DatasetVersionVO(
                            result.getString("version_id"),
                            result.getString("version"),
                            result.getString("content_hash"),
                            result.getString("status"),
                            result.getLong("sample_count"),
                            Map.of(
                                    "TRAIN",
                                    result.getLong("train_count"),
                                    "EVAL",
                                    result.getLong("eval_count"),
                                    "GOLD",
                                    result.getLong("gold_count")),
                            parents,
                            result.getObject("created_at", OffsetDateTime.class),
                            result.getString("privacy_status"),
                            result.getString("leakage_status"),
                            result.getBoolean("import_complete"),
                            result.getString("import_task_id"));

            return new DatasetVersionRow(
                    view,
                    result.getString("project_id"),
                    result.getString("dataset_id"),
                    Modality.valueOf(result.getString("modality")),
                    result.getString("import_task_id"),
                    result.getString("storage_uri"));
        } catch (IOException exception) {
            throw new SQLException("版本父引用无法恢复");
        }
    }

    /**
     * 恢复分片定位。
     *
     * @param result 结果行。
     * @param index 行序号。
     * @return 分片。
     * @throws SQLException 读取失败。
     */
    private DatasetShard shardRow(ResultSet result, int index) throws SQLException {
        return new DatasetShard(
                result.getInt("shard_index"),
                result.getString("object_key"),
                result.getString("object_version_id"),
                result.getInt("sample_count"),
                result.getLong("storage_bytes"));
    }
}
