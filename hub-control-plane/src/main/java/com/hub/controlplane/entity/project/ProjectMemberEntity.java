package com.hub.controlplane.entity.project;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 项目成员及组织账号的安全查询投影，写入使用完整复合键。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "project_members", autoResultMap = true)
public class ProjectMemberEntity {

    /** 成员标识，实际关联键还包括项目。 */
    @TableId(value = "subject_id", type = IdType.INPUT)
    private String subjectId;

    /** 项目隔离标识。 */
    private String projectId;

    /** 成员显示名称投影。 */
    @TableField(exist = false)
    private String name;

    /** 组织邮箱投影。 */
    @TableField(exist = false)
    private String email;

    /** 项目角色名称。 */
    private String role;
}
