package com.hub.controlplane.converter.auth;

import com.hub.controlplane.entity.auth.UserAccountEntity;
import com.hub.core.bo.auth.UserAccount;
import java.util.Optional;

/** 组织账号数据库实体与 core 账号的无状态转换。 */
public final class UserAccountConverter {

    /** 无状态转换器不允许实例化。 */
    private UserAccountConverter() {}

    /**
     * 将数据库实体恢复为内部账号，不让 ORM 类型穿过服务契约。
     *
     * @param entity 数据库实体。
     * @return 内部账号。
     */
    public static UserAccount account(UserAccountEntity entity) {
        return new UserAccount(
                entity.getId(),
                entity.getUsername(),
                entity.getName(),
                entity.getEmail(),
                entity.getPasswordHash(),
                entity.isEnabled(),
                entity.isPlatformAdmin(),
                entity.isProjectCreator());
    }

    /**
     * 保留账号不存在的语义。
     *
     * @param entity 数据库查询结果。
     * @return 内部账号或空。
     */
    public static Optional<UserAccount> account(Optional<UserAccountEntity> entity) {
        return entity.map(UserAccountConverter::account);
    }

    /**
     * 将已完成业务校验的账号转换为持久化实体。
     *
     * @param account 内部账号。
     * @return 数据库实体。
     */
    public static UserAccountEntity entity(UserAccount account) {
        return new UserAccountEntity(
                account.getId(),
                account.getUsername(),
                account.getName(),
                account.getEmail(),
                account.getPasswordHash(),
                account.isEnabled(),
                account.isPlatformAdmin(),
                account.isProjectCreator());
    }
}
