package com.hub.core.dto.project;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

/** 添加已存在组织账号的项目成员请求。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MemberWriteRequest {
    /** 已有组织账号邮箱。 */
    @NotBlank @Email @Size(max = 200)
    private String email;

    /** 成员角色。 */
    @NotNull
    private ProjectRole role;

}
