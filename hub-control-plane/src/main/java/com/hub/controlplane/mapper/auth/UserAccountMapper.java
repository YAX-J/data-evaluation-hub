package com.hub.controlplane.mapper.auth;

import com.hub.core.bo.auth.UserAccount;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 只访问控制面拥有的真实账号与会话表。 */
@Repository
@Profile("middleware")
@RequiredArgsConstructor
public class UserAccountMapper {

    /** 控制面数据源。 */
    private final JdbcTemplate jdbc;

    /**
     * 按账号标识读取账号。
     *
     * @param id 账号标识。
     * @return 已存在账号或空。
     */
    public Optional<UserAccount> findById(String id) {
        return jdbc.query("SELECT * FROM user_accounts WHERE subject_id=?", this::row, id).stream()
                .findFirst();
    }

    /**
     * 按不区分大小写的登录名或邮箱读取账号。
     *
     * @param login 登录名或邮箱。
     * @return 唯一账号或空。
     */
    public Optional<UserAccount> findByLogin(String login) {
        return jdbc
                .query(
                        """
                            SELECT *
                            FROM user_accounts
                            WHERE lower(username)=lower(?) OR lower(email)=lower(?)\
                            """,
                        this::row,
                        login,
                        login)
                .stream()
                .findFirst();
    }

    /**
     * 按邮箱读取已启用的组织账号。
     *
     * @param email 邮箱。
     * @return 已启用账号或空。
     */
    public Optional<UserAccount> findByEmail(String email) {
        return jdbc
                .query(
                        "SELECT * FROM user_accounts WHERE lower(email)=lower(?) AND enabled",
                        this::row,
                        email)
                .stream()
                .findFirst();
    }

    /** 使用事务级锁串行化首次管理员创建与账号命名空间校验。 */
    public void lockAccounts() {
        jdbc.execute("SELECT pg_advisory_xact_lock(72590121)");
    }

    /**
     * 统计现有账号数，仅用于空库初始化。
     *
     * @return 账号数。
     */
    public long count() {
        return jdbc.queryForObject("SELECT count(*) FROM user_accounts", Long.class);
    }

    /**
     * 保存已经哈希密码的真实账号。
     *
     * @param account 已校验账号。
     */
    public void insert(UserAccount account) {
        jdbc.update(
                """
                    INSERT INTO user_accounts(subject_id,username,display_name,email,password_hash,
                    enabled,platform_admin,project_creator)
                    VALUES (?,?,?,?,?,?,?,?)\
                    """,
                account.getId(),
                account.getUsername(),
                account.getName(),
                account.getEmail(),
                account.getPasswordHash(),
                account.isEnabled(),
                account.isPlatformAdmin(),
                account.isProjectCreator());
    }

    /**
     * 恢复账号内部载体，密码哈希不进入响应视图。
     *
     * @param rs 当前数据库行。
     * @param index 行号。
     * @return 内部账号。
     * @throws SQLException 数据库读取失败。
     */
    private UserAccount row(ResultSet rs, int index) throws SQLException {
        return new UserAccount(
                rs.getString("subject_id"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("email"),
                rs.getString("password_hash"),
                rs.getBoolean("enabled"),
                rs.getBoolean("platform_admin"),
                rs.getBoolean("project_creator"));
    }
}
