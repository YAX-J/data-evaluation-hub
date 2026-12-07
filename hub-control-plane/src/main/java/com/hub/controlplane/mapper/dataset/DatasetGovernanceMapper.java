package com.hub.controlplane.mapper.dataset;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.controlplane.entity.dataset.DatasetReferenceEntity;
import com.hub.controlplane.entity.dataset.LineageEdgeProjection;
import com.hub.controlplane.entity.dataset.LineageNodeProjection;
import com.hub.controlplane.entity.dataset.SharedDatasetProjection;
import com.hub.controlplane.entity.dataset.SharingRequestEntity;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Param;

/** DatasetGovernanceMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface DatasetGovernanceMapper extends BaseMapper<SharingRequestEntity> {

    /**
     * 在数据库中递归查询指定方向的完整血缘节点。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @param versionId 本项目版本标识。
     * @param upstream 是否向上追溯父版本。
     * @param downstream 是否向下追踪子版本。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<LineageNodeProjection> nodes(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId,
            @Param("versionId") String versionId,
            @Param("upstream") boolean upstream,
            @Param("downstream") boolean downstream);

    /**
     * 在数据库中查询可达节点之间的真实血缘边。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @param versionId 本项目版本标识。
     * @param upstream 是否向上追溯父版本。
     * @param downstream 是否向下追踪子版本。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<LineageEdgeProjection> edges(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId,
            @Param("versionId") String versionId,
            @Param("upstream") boolean upstream,
            @Param("downstream") boolean downstream);

    /**
     * 写入固定发布版本及预期可见性的共享申请。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insertRequest(
            @Param("projectId") String projectId,
            @Param("entity") SharingRequestEntity entity);

    /**
     * 按项目、数据集和申请标识读取共享审批记录。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @param id 资源标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<SharingRequestEntity> findRequest(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId,
            @Param("id") String id);

    /**
     * 读取当前项目数据集的完整审批清单。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<SharingRequestEntity> requests(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId);

    /**
     * 仅将待审批申请更新为本次终态决策。
     *
     * @param projectId 项目隔离标识。
     * @param requestId 当前项目共享申请标识。
     * @param subjectId 真实主体标识。
     * @param status 目标状态。
     * @param reason 本次终态审批依据。
     * @return 受影响行数。
     */
    int decide(
            @Param("projectId") String projectId,
            @Param("requestId") String requestId,
            @Param("subjectId") String subjectId,
            @Param("status") String status,
            @Param("reason") String reason);

    /**
     * 更新本项目数据集经过批准的共享可见性。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @param visibility 经过审批的目标可见性。
     * @return 受影响行数。
     */
    int approveVisibility(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId,
            @Param("visibility") String visibility);

    /**
     * 幂等启用精确批准版本的共享白名单。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @param versionId 本项目版本标识。
     * @param requestId 当前项目共享申请标识。
     * @return 受影响行数。
     */
    int grantVersion(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId,
            @Param("versionId") String versionId,
            @Param("requestId") String requestId);

    /**
     * 撤回当前项目数据集的共享可见性。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @return 受影响行数。
     */
    int revoke(@Param("projectId") String projectId, @Param("datasetId") String datasetId);

    /**
     * 停用当前项目数据集的全部共享版本白名单。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @return 受影响行数。
     */
    int inactivateVersions(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId);

    /**
     * 经服务鉴权后查询组织批准共享白名单，仅此只读目录允许跨项目。
     *
     * @param projectId 项目隔离标识。
     * @param query 按字面量匹配的名称关键词。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<SharedDatasetProjection> catalog(
            @Param("projectId") String projectId,
            @Param("query") String query,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 按组织批准的共享白名单统计可引用版本。
     *
     * @param projectId 项目隔离标识。
     * @param query 按字面量匹配的名称关键词。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long catalogCount(@Param("projectId") String projectId, @Param("query") String query);

    /**
     * 锁定并读取源项目的精确批准共享快照。
     *
     * @param projectId 项目隔离标识。
     * @param datasetId 本项目数据集标识。
     * @param versionId 本项目版本标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<SharedDatasetProjection> shared(
            @Param("projectId") String projectId,
            @Param("datasetId") String datasetId,
            @Param("versionId") String versionId);

    /**
     * 为目标项目幂等保存固定版本只读引用。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insertReference(
            @Param("projectId") String projectId,
            @Param("entity") DatasetReferenceEntity entity);

    /**
     * 按目标项目和引用标识读取本项目引用。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<DatasetReferenceEntity> findReference(
            @Param("projectId") String projectId,
            @Param("id") String id);

    /**
     * 按目标项目和固定源版本读取已有引用。
     *
     * @param projectId 项目隔离标识。
     * @param sourceProjectId 经过共享白名单校验的源项目。
     * @param sourceDatasetId 固定源数据集标识。
     * @param sourceVersionId 固定批准源版本标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<DatasetReferenceEntity> findReferenceBySource(
            @Param("projectId") String projectId,
            @Param("sourceProjectId") String sourceProjectId,
            @Param("sourceDatasetId") String sourceDatasetId,
            @Param("sourceVersionId") String sourceVersionId);

    /**
     * 解析本项目真实主体提交键绑定的引用。
     *
     * @param projectId 项目隔离标识。
     * @param hash 已冻结输入或提交键的摘要。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<DatasetReferenceEntity> findReferenceKey(
            @Param("projectId") String projectId,
            @Param("hash") String hash);

    /**
     * 幂等保存本项目提交键与引用的稳定绑定。
     *
     * @param projectId 项目隔离标识。
     * @param hash 已冻结输入或提交键的摘要。
     * @param referenceId 当前项目实际引用标识。
     * @return 受影响行数。
     */
    int bindReferenceKey(
            @Param("projectId") String projectId,
            @Param("hash") String hash,
            @Param("referenceId") String referenceId);

    /**
     * 检查已结束审批与重放请求的依据是否一致。
     *
     * @param projectId 项目隔离标识。
     * @param requestId 当前项目共享申请标识。
     * @param reason 本次终态审批依据。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    boolean decisionMatches(
            @Param("projectId") String projectId,
            @Param("requestId") String requestId,
            @Param("reason") String reason);

    /**
     * 分页读取目标项目自己的固定版本引用。
     *
     * @param projectId 项目隔离标识。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<DatasetReferenceEntity> references(
            @Param("projectId") String projectId,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 统计当前目标项目持有的引用数量。
     *
     * @param projectId 项目隔离标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long referenceCount(@Param("projectId") String projectId);
}
