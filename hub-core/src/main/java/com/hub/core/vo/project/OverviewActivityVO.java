package com.hub.core.vo.project;

import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 项目概览中的最近审计活动，标题直接使用只追加审计的 action。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OverviewActivityVO {

    /** 审计事件标识。 */
    private String id;

    /** 审计操作名称，对应 project_audit_events.action。 */
    private String title;

    /** 活动来源类型，固定为 AUDIT。 */
    private String type;

    /** 审计记录时间。 */
    private OffsetDateTime createdAt;
}
