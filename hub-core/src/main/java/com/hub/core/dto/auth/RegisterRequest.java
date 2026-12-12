package com.hub.core.dto.auth;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonProperty.Access;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.ToString;

/** 匿名用户自助注册时提交的账号资料。 */
@Data
public class RegisterRequest {

    /** 唯一登录名。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_.@-]{3,100}")
    private String username;

    /** 显示名称。 */
    @NotBlank
    @Size(max = 100)
    private String name;

    /** 唯一联系邮箱。 */
    @NotBlank
    @Email
    @Size(max = 200)
    private String email;

    /** 初始密码，最少十二位，仅接受写入。 */
    @NotBlank
    @Size(min = 12, max = 72)
    @ToString.Exclude
    @JsonProperty(access = Access.WRITE_ONLY)
    private String password;

    /** 管理员签发的邮箱绑定凭证。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{43}")
    @ToString.Exclude
    @JsonProperty(access = Access.WRITE_ONLY)
    private String invitationCode;
}
