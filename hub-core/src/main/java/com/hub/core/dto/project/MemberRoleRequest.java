package com.hub.core.dto.project;

import com.hub.core.enums.ProjectRole;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 更新成员项目角色。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MemberRoleRequest {

    /** 新的项目角色。 */
    @NotNull
    private ProjectRole role;
}
