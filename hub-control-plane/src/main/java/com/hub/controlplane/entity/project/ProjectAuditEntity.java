package com.hub.controlplane.entity.project;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 项目只追加审计的数据库实体。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "project_audit_events", autoResultMap = true)
public class ProjectAuditEntity {

    /** 业务层生成的审计标识。 */
    @TableId(value = "event_id", type = IdType.INPUT)
    private String id;

    /** 项目隔离标识。 */
    private String projectId;

    /** 真实操作主体。 */
    private String subjectId;

    /** 受控操作名称。 */
    private String action;

    /** 审计资源标识。 */
    private String resourceId;

    /** 数据库记录时间。 */
    private OffsetDateTime createdAt;
}
