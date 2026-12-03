package com.hub.core.bo.project;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.enums.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.*;
import java.util.*;

/** 控制面项目持久化载体。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ProjectRow {
    /** 项目标识。 */

    private String id;

    /** 名称。 */

    private String name;

    /** 说明。 */

    private String description;

    /** 创建时间。 */

    private OffsetDateTime createdAt;

    /** 当前查询主体角色。 */

    private ProjectRole role;

    /** 是否已归档。 */

    private boolean archived;

}
