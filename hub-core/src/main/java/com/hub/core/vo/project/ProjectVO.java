package com.hub.core.vo.project;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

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
