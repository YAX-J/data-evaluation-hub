package com.hub.controlplane.mapper.registry;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.controlplane.entity.registry.PluginEntity;
import com.hub.core.enums.ManagedStatus;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Param;

/** PluginMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface PluginMapper extends BaseMapper<PluginEntity> {

    /**
     * 按稳定排序读取当前项目的有界分页。
     *
     * @param projectId 项目隔离标识。
     * @param query 按字面量匹配的名称关键词。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<PluginEntity> list(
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
     * 查询当前项目中指定标识的实体。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<PluginEntity> find(@Param("projectId") String projectId, @Param("id") String id);

    /**
     * 插入已校验的冻结插件描述，JSONB 转换在 SQL 中完成。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insert(@Param("projectId") String projectId, @Param("entity") PluginEntity entity);

    /**
     * 保留项目、主键和修订号条件，仅返回受影响行数。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @param status 目标状态。
     * @param revision 期望修订号。
     * @return 受影响行数。
     */
    int status(
            @Param("projectId") String projectId,
            @Param("id") String id,
            @Param("status") ManagedStatus status,
            @Param("revision") long revision);
}
