package com.hub.core.bo.eval;

import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 等待核对的持久化父评测及其提交身份。 */
@Data
@AllArgsConstructor
public class EvalReconcileCandidate {

    /** 父评测所属项目。 */
    private final String projectId;

    /** 父运行标识。 */
    private final String id;

    /** 原始提交者。 */
    private final String subject;

    /** 本次后台领取更新的到期时间，用于拒绝过期结果。 */
    private final OffsetDateTime retryAt;
}
