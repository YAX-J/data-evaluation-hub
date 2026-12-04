package com.hub.core.dto.auth;

import com.hub.core.enums.Permission;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 受信服务请求控制面校验当前会话及项目权限。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuthorizationRequest {

    /** 所访问项目。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String projectId;

    /** 所需项目权限。 */
    @NotNull
    private Permission permission;

    /** 是否为修改操作；修改必须额外校验会话内 CSRF。 */
    private boolean write;
}
