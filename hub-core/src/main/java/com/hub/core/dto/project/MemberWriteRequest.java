package com.hub.core.dto.project;

import com.hub.core.enums.ProjectRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 添加已存在组织账号的项目成员请求。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MemberWriteRequest {

    /** 已有组织账号邮箱。 */
    @NotBlank
    @Email
    @Size(max = 200)
    private String email;

    /** 成员角色。 */
    @NotNull
    private ProjectRole role;
}
