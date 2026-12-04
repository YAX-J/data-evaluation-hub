package com.hub.core.dto.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonProperty.Access;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 真实账号登录请求；密码不进入日志。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LoginRequest {

    /** 登录名或邮箱。 */
    @NotBlank
    @Size(max = 200)
    private String username;

    /** 用户密码，禁止输出到日志。 */
    @NotBlank
    @Size(max = 72)
    @ToString.Exclude
    @JsonProperty(access = Access.WRITE_ONLY)
    private String password;
}
