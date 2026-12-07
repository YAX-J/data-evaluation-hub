package com.hub.controlplane.mapper.credential;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.controlplane.entity.credential.CredentialEntity;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Param;

/** CredentialMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface CredentialMapper extends BaseMapper<CredentialEntity> {

    /**
     * 显式只读元数据投影，严禁读取 IV 和认证密文。
     *
     * @param projectId 项目隔离标识。
     * @param query 按字面量匹配的名称关键词。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<CredentialEntity> list(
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
     * 按项目读取安全元数据，显式排除密文与 IV 列。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<CredentialEntity> metadata(
            @Param("projectId") String projectId,
            @Param("id") String id);

    /**
     * 受控内部密文读取，保留项目和凭证行锁。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<CredentialEntity> find(@Param("projectId") String projectId, @Param("id") String id);

    /**
     * 只接收已加密实体，字节列使用 PostgreSQL JDBC 二进制绑定。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insert(@Param("projectId") String projectId, @Param("entity") CredentialEntity entity);

    /**
     * 按项目、主键及原修订号更新，冲突由服务层判断。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int update(@Param("projectId") String projectId, @Param("entity") CredentialEntity entity);
}
