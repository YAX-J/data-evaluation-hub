package com.hub.core.vo.project;

import com.hub.core.enums.Permission;
import com.hub.core.enums.ProjectRole;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 已授权项目及当前成员角色。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectVO {

    /** 项目标识。 */
    @NotBlank
    private String id;

    /** 项目名称。 */
    @NotBlank
    private String name;

    /** 项目说明。 */
    @NotNull
    private String description;

    /** 当前主体的项目角色。 */
    @NotNull
    private ProjectRole role;

    /** 当前项目权限集合。 */
    @NotNull
    private List<Permission> permissions;

    /** 创建时间。 */
    @NotNull
    private OffsetDateTime createdAt;
}
