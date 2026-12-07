package com.hub.pipeline.mapper.pipeline;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.pipeline.entity.pipeline.PipelineOperatorStateEntity;
import com.hub.pipeline.entity.pipeline.PipelineRunEntity;
import com.hub.pipeline.entity.pipeline.PipelineSampleMarkerEntity;
import com.hub.pipeline.entity.pipeline.PipelineShardEntity;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Param;

/** PipelineRunMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface PipelineRunMapper extends BaseMapper<PipelineRunEntity> {

    /**
     * 按明确归属执行find数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @param lock 是否加事务行锁。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<PipelineRunEntity> find(
            @Param("projectId") String projectId,
            @Param("id") String id,
            @Param("lock") boolean lock);

    /**
     * 按明确归属执行byKey数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param pipelineId 受控的pipelineId参数。
     * @param subjectId 真实主体标识。
     * @param key 幂等请求键。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<PipelineRunEntity> byKey(
            @Param("projectId") String projectId,
            @Param("pipelineId") String pipelineId,
            @Param("subjectId") String subjectId,
            @Param("key") String key);

    /**
     * 按明确归属执行list数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param pipelineId 受控的pipelineId参数。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<PipelineRunEntity> list(
            @Param("projectId") String projectId,
            @Param("pipelineId") String pipelineId,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 按明确归属执行count数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param pipelineId 受控的pipelineId参数。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long count(@Param("projectId") String projectId, @Param("pipelineId") String pipelineId);

    /**
     * 按明确归属执行insert数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insert(@Param("projectId") String projectId, @Param("entity") PipelineRunEntity entity);

    /**
     * 按明确归属执行bind数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @param taskId 受控的taskId参数。
     * @return 受影响行数。
     */
    int bind(
            @Param("projectId") String projectId,
            @Param("id") String id,
            @Param("taskId") String taskId);

    /**
     * 按明确归属执行claim数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @param attempt 受控的attempt参数。
     * @return 受影响行数。
     */
    int claim(
            @Param("projectId") String projectId,
            @Param("id") String id,
            @Param("attempt") int attempt);

    /**
     * 按明确归属执行save数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int save(@Param("projectId") String projectId, @Param("entity") PipelineRunEntity entity);

    /**
     * 按明确归属执行shards数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param runId 受控的runId参数。
     * @param nodeId 受控的nodeId参数。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<PipelineShardEntity> shards(
            @Param("projectId") String projectId,
            @Param("runId") String runId,
            @Param("nodeId") String nodeId);

    /**
     * 按明确归属执行insertShard数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insertShard(
            @Param("projectId") String projectId,
            @Param("entity") PipelineShardEntity entity);

    /**
     * 批量核对当前节点已提交的轻量身份目录，不全量加载历史样本。
     *
     * @param projectId 项目。
     * @param runId 固定运行。
     * @param nodeId 固定节点。
     * @param phase 输入或输出边界。
     * @param ids 当前至多一千条标识。
     * @return 当前批次命中的轻量摘要。
     */
    List<PipelineSampleMarkerEntity> markers(
            @Param("projectId") String projectId,
            @Param("runId") String runId,
            @Param("nodeId") String nodeId,
            @Param("phase") String phase,
            @Param("ids") List<String> ids);

    /**
     * 在检查点事务内批量保存已确认身份，最多一千条，不写入原始载荷。
     *
     * @param projectId 项目。
     * @param runId 固定运行。
     * @param nodeId 固定节点。
     * @param phase 输入或输出边界。
     * @param markers 已验证的新身份目录。
     * @return 受影响行数。
     */
    int remember(
            @Param("projectId") String projectId,
            @Param("runId") String runId,
            @Param("nodeId") String nodeId,
            @Param("phase") String phase,
            @Param("markers") List<PipelineSampleMarkerEntity> markers);

    /**
     * 后台只查询至多二十个已绑定任务的非终态运行，随后按每条项目归属确认全局终态。
     *
     * @return 受控后台运行目录。
     */
    List<PipelineRunEntity> pendingReconciliation();

    /**
     * 数据库聚合本运行实际已提交暂存字节数，不扫描样本正文。
     *
     * @param projectId 项目。
     * @param runId 固定运行。
     * @return 实际暂存字节数。
     */
    long stageBytes(@Param("projectId") String projectId, @Param("runId") String runId);

    /**
     * 读取当前节点的一项已提交状态。
     *
     * @param projectId 项目。
     * @param runId 固定运行。
     * @param nodeId 当前节点。
     * @param key 状态键摘要。
     * @return 已提交值，未找到时为空。
     */
    String operatorValue(
            @Param("projectId") String projectId,
            @Param("runId") String runId,
            @Param("nodeId") String nodeId,
            @Param("key") String key);

    /**
     * 读取命中 LSH 桶的有界候选摘要。
     *
     * @param projectId 项目。
     * @param runId 固定运行。
     * @param nodeId 当前节点。
     * @param bands 逗号分隔的桶。
     * @param limit 读取上界。
     * @return 候选词项摘要。
     */
    List<String> operatorCandidates(
            @Param("projectId") String projectId,
            @Param("runId") String runId,
            @Param("nodeId") String nodeId,
            @Param("bands") String bands,
            @Param("limit") int limit);

    /**
     * 在通过代次验证的检查点事务中写入节点状态。
     *
     * @param projectId 项目。
     * @param runId 固定运行。
     * @param nodeId 当前节点。
     * @param values 当前批次的去重标记或分层计数。
     * @return 受影响行数。
     */
    int rememberOperatorState(
            @Param("projectId") String projectId,
            @Param("runId") String runId,
            @Param("nodeId") String nodeId,
            @Param("values") List<PipelineOperatorStateEntity> values);
}
