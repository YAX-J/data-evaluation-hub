package com.hub.core.dto.project;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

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
