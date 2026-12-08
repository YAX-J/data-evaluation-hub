package com.hub.core.bo.eval;

import com.hub.core.dto.eval.EvalRunRequest;
import java.time.OffsetDateTime;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 评测任务的固定提交选项和已关联的真实子任务。 */
@Data
@AllArgsConstructor
public class EvalRunSnapshot {

    /** 评测任务标识。 */
    private String id;

    /** 原始固定请求。 */
    private EvalRunRequest request;

    /** 规范请求指纹。 */
    private String requestHash;

    /** 被测版本到控制面任务标识的关联。 */
    private Map<String, String> children;

    /** 评测任务创建时间。 */
    private OffsetDateTime createdAt;
}
