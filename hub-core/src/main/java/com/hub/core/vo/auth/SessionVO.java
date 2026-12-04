package com.hub.core.vo.auth;

import com.hub.core.enums.Permission;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 当前真实账号及组织级权限；不包含凭证。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SessionVO {

    /** 主体标识。 */
    @NotBlank
    private String id;

    /** 显示名称。 */
    @NotBlank
    private String name;

    /** 组织邮箱。 */
    @NotBlank
    private String email;

    /** 组织级权限，不包含其他项目权限。 */
    @NotNull
    private List<Permission> permissions;
}
