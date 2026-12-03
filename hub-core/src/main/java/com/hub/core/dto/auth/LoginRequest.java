package com.hub.core.dto.auth;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

/** 真实账号登录请求；密码不进入日志。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LoginRequest {
    /** 登录名或邮箱。 */
    @NotBlank @Size(max = 200)
    private String username;

    /** 用户密码，禁止输出到日志。 */
    @NotBlank @Size(max = 72) @ToString.Exclude
    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
    private String password;

}
