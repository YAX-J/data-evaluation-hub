package com.hub.controlplane.entity.auth;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 组织认证限流实体，不存储登录名或来源明文。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "auth_login_attempts", autoResultMap = true)
public class LoginAttemptEntity {

    /** 已哈希的登录或来源作用域。 */
    @TableId(value = "scope_hash", type = IdType.INPUT)
    private String scopeHash;

    /** 当前窗口的尝试次数。 */
    private int attempts;

    /** 窗口开始时间。 */
    private OffsetDateTime windowStart;
}
