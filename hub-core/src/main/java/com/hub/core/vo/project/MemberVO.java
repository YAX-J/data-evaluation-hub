package com.hub.core.vo.project;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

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
