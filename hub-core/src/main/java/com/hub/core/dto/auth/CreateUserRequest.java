package com.hub.core.dto.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonProperty.Access;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 组织管理员创建真实账号的请求。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateUserRequest {

    /** 不可重复的登录名。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_.@-]{3,100}")
    private String username;

    /** 显示名称。 */
    @NotBlank
    @Size(max = 100)
    private String name;

    /** 不可重复的组织邮箱。 */
    @NotBlank
    @Email
    @Size(max = 200)
    private String email;

    /** 初始密码，至少十二位。 */
    @NotBlank
    @Size(min = 12, max = 72)
    @ToString.Exclude
    @JsonProperty(access = Access.WRITE_ONLY)
    private String password;

    /** 是否允许创建项目；不授予组织账号管理权。 */
    private boolean projectCreator;
}
