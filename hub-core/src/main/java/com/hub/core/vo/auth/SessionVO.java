package com.hub.core.vo.auth;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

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
