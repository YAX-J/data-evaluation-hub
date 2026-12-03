package com.hub.core.dto.auth;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

/** 受信服务请求控制面校验当前会话及项目权限。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuthorizationRequest {
    /** 所访问项目。 */
    @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String projectId;

    /** 所需项目权限。 */
    @NotNull
    private Permission permission;

    /** 是否为修改操作；修改必须额外校验会话内 CSRF。 */

    private boolean write;

}
