package com.hub.core.dto.auth;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

/** 组织管理员创建真实账号的请求。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateUserRequest {
    /** 不可重复的登录名。 */
    @NotBlank @Pattern(regexp = "[A-Za-z0-9_.@-]{3,100}")
    private String username;

    /** 显示名称。 */
    @NotBlank @Size(max = 100)
    private String name;

    /** 不可重复的组织邮箱。 */
    @NotBlank @Email @Size(max = 200)
    private String email;

    /** 初始密码，至少十二位。 */
    @NotBlank @Size(min = 12, max = 72) @ToString.Exclude
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private String password;

    /** 是否允许创建项目；不授予组织账号管理权。 */

    private boolean projectCreator;

}
