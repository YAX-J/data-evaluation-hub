package com.hub.core.dto.auth;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 组织管理员签发注册邀请的请求。 */
@Data
public class RegistrationInviteRequest {

    /** 通过组织可信渠道核对的收件邮箱。 */
    @Email
    @NotBlank
    @Size(max = 200)
    private String email;
}
