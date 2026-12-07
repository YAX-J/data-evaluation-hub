package com.hub.pipeline.mapper.pipeline;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.pipeline.entity.pipeline.PipelineDefinitionEntity;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Param;

/** PipelineDefinitionMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface PipelineDefinitionMapper extends BaseMapper<PipelineDefinitionEntity> {

    /**
     * 按明确归属执行find数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @param lock 是否加事务行锁。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<PipelineDefinitionEntity> find(
            @Param("projectId") String projectId,
            @Param("id") String id,
            @Param("lock") boolean lock);

    /**
     * 按明确归属执行list数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param query 按字面量匹配的名称关键词。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<PipelineDefinitionEntity> list(
            @Param("projectId") String projectId,
            @Param("query") String query,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 按明确归属执行count数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param query 按字面量匹配的名称关键词。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long count(@Param("projectId") String projectId, @Param("query") String query);

    /**
     * 按明确归属执行insert数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insert(
            @Param("projectId") String projectId,
            @Param("entity") PipelineDefinitionEntity entity);

    /**
     * 按明确归属执行update数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int update(
            @Param("projectId") String projectId,
            @Param("entity") PipelineDefinitionEntity entity);
}
