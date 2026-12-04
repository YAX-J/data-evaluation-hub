package com.hub.core.dto.project;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 项目创建或完整更新请求；配额使用独立接口配置。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectWriteRequest {

    /** 项目名称。 */
    @NotBlank
    @Size(max = 80)
    private String name;

    /** 项目说明，允许空字符串。 */
    @NotNull
    @Size(max = 1000)
    private String description;
}
