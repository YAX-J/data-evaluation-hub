package com.hub.controlplane.entity.project;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 项目持久化实体，角色为当前查询的投影而非项目共享状态。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "projects", autoResultMap = true)
public class ProjectEntity {

    /** 项目隔离标识，由业务层生成。 */
    @TableId(value = "project_id", type = IdType.INPUT)
    private String id;

    /** 项目名称。 */
    private String name;

    /** 项目说明。 */
    private String description;

    /** 创建时间。 */
    private OffsetDateTime createdAt;

    /** 归档标记。 */
    private boolean archived;

    /** 当前主体角色，仅用于查询投影。 */
    @TableField(exist = false)
    private String role;
}
