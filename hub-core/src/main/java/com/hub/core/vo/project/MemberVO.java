package com.hub.core.vo.project;

import com.hub.core.enums.ProjectRole;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 已有账号的项目成员视图。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MemberVO {

    /** 账号标识。 */
    @NotBlank
    private String id;

    /** 显示名称。 */
    @NotBlank
    private String name;

    /** 组织邮箱。 */
    @NotBlank
    private String email;

    /** 项目角色。 */
    @NotNull
    private ProjectRole role;
}
