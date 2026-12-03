package com.hub.core.dto.project;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

/** 项目创建或完整更新请求；配额使用独立接口配置。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectWriteRequest {
    /** 项目名称。 */
    @NotBlank @Size(max = 80)
    private String name;

    /** 项目说明，允许空字符串。 */
    @NotNull @Size(max = 1000)
    private String description;

}
