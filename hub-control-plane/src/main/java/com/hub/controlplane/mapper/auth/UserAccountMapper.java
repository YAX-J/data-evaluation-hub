package com.hub.controlplane.mapper.auth;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.controlplane.entity.auth.UserAccountEntity;
import java.util.Optional;
import org.apache.ibatis.annotations.Param;

/** UserAccountMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface UserAccountMapper extends BaseMapper<UserAccountEntity> {

    /**
     * 按组织账号作用域读取id，该表不属于任何项目。
     *
     * @param id 资源标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<UserAccountEntity> findById(@Param("id") String id);

    /**
     * 按组织账号作用域读取login，该表不属于任何项目。
     *
     * @param login 受控的login参数。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<UserAccountEntity> findByLogin(@Param("login") String login);

    /**
     * 按组织账号作用域读取email，该表不属于任何项目。
     *
     * @param email 受控的email参数。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<UserAccountEntity> findByEmail(@Param("email") String email);

    /**
     * 确认历史账号的邮箱，已确认账号拒绝重复兑换。
     *
     * @param id 通过密码校验的主体。
     * @return 更新行数。
     */
    int confirmIdentity(@Param("id") String id);

    /** 保留首次账号初始化的事务级 advisory lock。 */
    void lockAccounts();

    /**
     * 统计组织账号，仅用于空库初始化。
     *
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long count();

    /**
     * 插入业务已哈希并生成标识的组织账号。
     *
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insert(@Param("entity") UserAccountEntity entity);
}
