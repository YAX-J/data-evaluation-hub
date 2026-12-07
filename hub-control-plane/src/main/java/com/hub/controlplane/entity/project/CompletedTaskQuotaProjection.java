package com.hub.controlplane.entity.project;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 配额结算来源的终态任务查询投影。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CompletedTaskQuotaProjection {

    /** 真实任务绑定预占。 */
    private String reservationId;

    /** 任务原主体。 */
    private String subjectId;

    /** 真实已终止任务存储用量。 */
    private long storageBytes;

    /** 真实已终止任务 Token。 */
    private long tokens;
}
