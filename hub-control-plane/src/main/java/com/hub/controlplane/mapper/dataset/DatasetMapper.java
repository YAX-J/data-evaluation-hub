package com.hub.controlplane.mapper.dataset;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.controlplane.entity.dataset.DatasetDiffProjection;
import com.hub.controlplane.entity.dataset.DatasetEntity;
import com.hub.controlplane.entity.dataset.DatasetRefEntity;
import com.hub.controlplane.entity.dataset.DatasetReviewEntity;
import com.hub.controlplane.entity.dataset.DatasetSampleIndexEntity;
import com.hub.controlplane.entity.dataset.DatasetShardEntity;
import com.hub.controlplane.entity.dataset.DatasetVersionEntity;
import com.hub.controlplane.entity.dataset.LineageEntity;
import com.hub.core.vo.report.FeedbackProgressVO;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.mapping.ResultSetType;
import org.apache.ibatis.session.ResultHandler;

/** DatasetMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface DatasetMapper extends BaseMapper<DatasetEntity> {

    /**
     * 写入草稿来源样本，允许后续按样本追踪失败尝试。
     *
     * @param project 当前项目。
     * @param version 回流版本。
     * @param samples 样本标识。
     */
    void insertFeedbackSamples(
            @Param("project") String project, @Param("version") String version, @Param("samples") List<String> samples);

    /**
     * 读取本项目指定评测每个样本的最新尝试。
     *
     * @param project 当前项目。
     * @param task 源评测。
     * @param samples 样本到历史版本引用的有界映射。
     * @return 导入和版本状态。
     */
    List<FeedbackProgressVO> feedbackProgress(
            @Param("project") String project, @Param("task") String task, @Param("samples") Map<String, String> samples);

    /**
     * 按项目与版本查询当前有界批次中已存在的样本标识。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @param ids 本次至多一千条样本标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<String> existingSampleIds(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId,
            @Param("ids") List<String> ids);

    /**
     * 写入业务已完成校验并生成标识的实体。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insert(@Param("projectId") String projectId, @Param("entity") DatasetEntity entity);

    /**
     * 查询当前项目中指定标识的实体。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<DatasetEntity> find(@Param("projectId") String projectId, @Param("id") String id);

    /**
     * 按稳定排序读取当前项目的有界分页。
     *
     * @param projectId 项目隔离标识。
     * @param query 按字面量匹配的名称关键词。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<DatasetEntity> list(
            @Param("projectId") String projectId,
            @Param("query") String query,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 统计当前项目满足同样条件的记录数。
     *
     * @param projectId 项目隔离标识。
     * @param query 按字面量匹配的名称关键词。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long count(@Param("projectId") String projectId, @Param("query") String query);

    /**
     * 统计当前项目内的数据集总数。
     *
     * @param projectId 项目隔离标识。
     * @return 数据集数量，没有数据时为 0。
     */
    long projectDatasetCount(@Param("projectId") String projectId);

    /**
     * 汇总当前项目已发布版本的样本数。
     *
     * <p>口径为全部 PUBLISHED 版本的 sample_count 之和，同一数据集存在多个已发布版本时会重复累计。
     *
     * @param projectId 项目隔离标识。
     * @return 已发布版本样本数合计，没有数据时为 0。
     */
    long publishedSampleTotal(@Param("projectId") String projectId);

    /**
     * 统计当前项目的版本总数，包含草稿版本。
     *
     * @param projectId 项目隔离标识。
     * @return 版本数量，没有数据时为 0。
     */
    long projectVersionCount(@Param("projectId") String projectId);

    /**
     * 写入绑定真实导入任务的草稿版本。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insertDraft(
            @Param("projectId") String projectId,
            @Param("entity") DatasetVersionEntity entity);

    /**
     * 写入经过血缘规则校验的父子版本边。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insertLineage(@Param("projectId") String projectId, @Param("entity") LineageEntity entity);

    /**
     * 按项目、数据集和版本读取快照并可加行锁。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @param id 资源标识。
     * @param lock 是否加事务行锁。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<DatasetVersionEntity> version(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId,
            @Param("id") String id,
            @Param("lock") boolean lock);

    /**
     * 按项目及数据集分页查询版本快照。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<DatasetVersionEntity> versions(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 统计本项目数据集的版本数量。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long versionCount(@Param("projectId") String projectId, @Param("datasetId") String datasetId);

    /**
     * 保存当前租约事务中已上传的分片定位。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insertShard(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId,
            @Param("entity") DatasetShardEntity entity);

    /**
     * 写入服务层已限制为至多一千条的有界样本目录。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @param samples 已由事务服务限制为至多一千条的样本目录。
     * @return 受影响行数。
     */
    int append(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId,
            @Param("samples") List<DatasetSampleIndexEntity> samples);

    /**
     * 原子累计当前版本的样本总数与各分区计数。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @param count 本次已经确认的样本数。
     * @param train 训练分区新增数量。
     * @param eval 评测分区新增数量。
     * @param gold 金标分区新增数量。
     * @return 受影响行数。
     */
    int incrementCounts(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId,
            @Param("count") int count,
            @Param("train") long train,
            @Param("eval") long eval,
            @Param("gold") long gold);

    /**
     * 读取指定项目版本已经提交的有序分片。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<DatasetShardEntity> shards(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId);

    /**
     * 按序号分页读取样本目录定位。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<DatasetSampleIndexEntity> samples(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 在固定版本中按有界样本标识读取真实目录。
     *
     * @param projectId 项目。
     * @param versionId 版本。
     * @param ids 明确选择的样本标识。
     * @return 真实样本位置。
     */
    List<DatasetSampleIndexEntity> samplesById(
            @Param("projectId") String projectId, @Param("versionId") String versionId, @Param("ids") List<String> ids);

    /**
     * 保存难例回流版本及其来源评测。
     *
     * @param projectId 项目。
     * @param datasetId 目标数据集。
     * @param versionId 已创建草稿。
     * @param runId 来源评测。
     */
    void insertFeedbackVersion(@Param("projectId") String projectId, @Param("datasetId") String datasetId,
            @Param("versionId") String versionId, @Param("runId") String runId);

    /**
     * 保存源版本、聚合评测及错误标签血缘。
     *
     * @param projectId 项目。
     * @param entity 源版本和目标版本。
     * @param tags 标签的受控 JSON 数组。
     */
    void insertFeedbackLineage(@Param("projectId") String projectId, @Param("entity") LineageEntity entity,
            @Param("tags") String tags);

    /**
     * 已通过正常发布校验后推进项目难例分支。
     *
     * @param projectId 项目。
     * @param datasetId 目标数据集。
     * @param versionId 已发布的版本。
     * @return 引用影响行数。
     */
    int advanceFeedbackBranch(@Param("projectId") String projectId, @Param("datasetId") String datasetId,
            @Param("versionId") String versionId);

    /**
     * 在外层事务中逐行回调完整目录；禁止转换为集合加载。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @param handler 逐行处理结果的流式回调。
     */
    @Options(resultSetType = ResultSetType.FORWARD_ONLY, fetchSize = 500)
    void fingerprintRows(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId,
            @Param("handler") ResultHandler<DatasetSampleIndexEntity> handler);

    /**
     * 保存导入完成标记及真实内容指纹和清单定位。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @param hash 全部真实样本的最终内容指纹。
     * @param uri 真实对象存储清单定位。
     * @param verifiedPrivacy 是否通过新版自动脱敏证明协议。
     * @return 受影响行数。
     */
    int imported(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId,
            @Param("hash") String hash,
            @Param("uri") String uri,
            @Param("verifiedPrivacy") boolean verifiedPrivacy);

    /**
     * 发布已完成审核的不可变版本快照。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @param hash 已冻结输入或提交键的摘要。
     * @return 受影响行数。
     */
    int publish(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId,
            @Param("hash") String hash);

    /**
     * 更新当前数据集的最后活动时间。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @return 受影响行数。
     */
    int touch(@Param("projectId") String projectId, @Param("datasetId") String datasetId);

    /**
     * 追加本项目不可修改的人工复核依据。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insertReview(
            @Param("projectId") String projectId,
            @Param("entity") DatasetReviewEntity entity);

    /**
     * 原子累加当前草稿的脱敏执行证据。
     *
     * <p>只要任一分片没有完整覆盖真实算子标记，证据种类保持为空，避免把部分覆盖误当成自动证据。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @param operatorId 冻结的脱敏算子标识。
     * @param operatorVersion 冻结的脱敏算子版本。
     * @param taskId 产生当前分片的真实任务标识。
     * @param covered 当前分片是否每一行都带真实脱敏算子标记。
     * @param redactedCount 当前分片累计替换或安全标记数量。
     * @return 受影响行数。
     */
    int appendPrivacyEvidence(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId,
            @Param("operatorId") String operatorId,
            @Param("operatorVersion") String operatorVersion,
            @Param("taskId") String taskId,
            @Param("covered") boolean covered,
            @Param("redactedCount") long redactedCount);

    /**
     * 更新草稿复核状态并按需绑定隐私证据。
     *
     * <p>证据种类为空时保持既有证据列不变，不会因为复核不通过而伪造或清除真实执行痕迹。
     *
     * @param projectId 项目隔离标识。
     * @param versionId 本项目版本标识。
     * @param privacy 人工隐私复核状态。
     * @param leakage 人工防泄漏复核状态。
     * @param evidenceKind 本次绑定的证据种类，空表示只更新状态。
     * @param attestedBy 人工确认主体，仅人工确认证据使用。
     * @param attestedAt 人工确认时间，仅人工确认证据使用。
     * @param reason 本次复核依据，写入证据理由。
     * @return 受影响行数。
     */
    int reviewStatuses(
            @Param("projectId") String projectId,
            @Param("versionId") String versionId,
            @Param("privacy") String privacy,
            @Param("leakage") String leakage,
            @Param("evidenceKind") String evidenceKind,
            @Param("attestedBy") String attestedBy,
            @Param("attestedAt") OffsetDateTime attestedAt,
            @Param("reason") String reason);

    /**
     * 仅向符合迁移条件的历史发布版本追加人工确认。
     *
     * @param projectId 项目。
     * @param datasetId 数据集。
     * @param versionId 版本。
     * @param subject 确认管理员。
     * @param reason 确认依据。
     * @return 实际新增记录数。
     */
    int insertHistoricalAttestation(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId,
            @Param("versionId") String versionId,
            @Param("subject") String subject,
            @Param("reason") String reason);

    /**
     * 在数据库中聚合两个同项目版本的完整样本差异。
     *
     * @param projectId 项目隔离标识。
     * @param from 当前项目内的旧版本标识。
     * @param to 当前项目内的新版本标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    DatasetDiffProjection diff(
            @Param("projectId") String projectId,
            @Param("from") String from,
            @Param("to") String to);

    /**
     * 查询当前项目数据集的分支与标签。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<DatasetRefEntity> refs(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId);

    /**
     * 移动经过期望原版本校验的已有分支。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int updateRef(@Param("projectId") String projectId, @Param("entity") DatasetRefEntity entity);

    /**
     * 创建已校验目标版本的新分支或标签。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insertRef(@Param("projectId") String projectId, @Param("entity") DatasetRefEntity entity);
}
