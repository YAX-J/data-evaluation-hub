package com.hub.core.bo.task;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 终止任务的受控结算来源，不由外部请求决定预占归属。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskQuotaUsage {

    /** 已绑定预占。 */
    private String reservationId;

    /** 原创建者。 */
    private String subjectId;

    /** 已记录的实际存储。 */
    private long storageBytes;

    /** 已记录的实际消耗。 */
    private long tokens;
}
