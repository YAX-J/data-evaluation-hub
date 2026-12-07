package com.hub.controlplane.entity.auth;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 控制面自有组织账号实体，ORM 注解不进入公共契约。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "user_accounts", autoResultMap = true)
public class UserAccountEntity {

    /** 组织账号标识，由业务层生成。 */
    @TableId(value = "subject_id", type = IdType.INPUT)
    private String id;

    /** 规范化登录名。 */
    private String username;

    /** 账号显示名称。 */
    @TableField("display_name")
    private String name;

    /** 组织邮箱。 */
    private String email;

    /** 仅内部使用的密码哈希，禁止日志输出。 */
    @ToString.Exclude
    private String passwordHash;

    /** 账号是否启用。 */
    private boolean enabled;

    /** 组织账号管理权限。 */
    private boolean platformAdmin;

    /** 组织创建项目权限。 */
    private boolean projectCreator;
}
