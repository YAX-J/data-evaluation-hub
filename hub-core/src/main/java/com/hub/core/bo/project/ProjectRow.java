package com.hub.core.bo.project;

import com.hub.core.enums.ProjectRole;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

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
