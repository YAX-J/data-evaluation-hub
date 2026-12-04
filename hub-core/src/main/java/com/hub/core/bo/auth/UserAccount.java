package com.hub.core.bo.auth;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 账号持久化载体，仅在服务内部使用。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UserAccount {

    /** 账号标识。 */
    private String id;

    /** 登录名。 */
    private String username;

    /** 显示名称。 */
    private String name;

    /** 邮箱。 */
    private String email;

    /** 密码哈希，禁止序列化及日志输出。 */
    @JsonIgnore
    @ToString.Exclude
    private String passwordHash;

    /** 账号是否启用。 */
    private boolean enabled;

    /** 组织账号管理员。 */
    private boolean platformAdmin;

    /** 允许创建项目。 */
    private boolean projectCreator;
}
