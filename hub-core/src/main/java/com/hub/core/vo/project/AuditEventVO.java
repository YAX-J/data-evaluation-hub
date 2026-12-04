package com.hub.core.vo.project;

import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 只追加的项目关键操作审计；不保存请求正文或凭证。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuditEventVO {

    /** 审计标识。 */
    private String id;

    /** 项目标识。 */
    private String projectId;

    /** 操作主体。 */
    private String subjectId;

    /** 操作类型。 */
    private String action;

    /** 目标资源标识。 */
    private String resourceId;

    /** 操作时间。 */
    private OffsetDateTime createdAt;
}
