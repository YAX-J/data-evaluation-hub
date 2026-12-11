package com.hub.core.bo.eval;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.dto.eval.EvalRunRequest;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import java.util.Map;
import lombok.Builder;
import lombok.Data;

/** 评测任务的固定提交选项和已关联的真实子任务；创建入口冻结字段并复制子任务关联。 */
@Data
public final class EvalRunSnapshot {

    /** 评测任务标识。 */
    @NotBlank
    private final String id;

    /** 原始固定请求。 */
    @NotNull
    private final EvalRunRequest request;

    /** 规范请求指纹。 */
    @NotBlank
    private final String requestHash;

    /** 被测版本到控制面任务标识的关联。 */
    @NotNull
    private final Map<String, String> children;

    /** 评测任务创建时间。 */
    @NotNull
    private final OffsetDateTime createdAt;

    /** 子任务分发失败时保存的安全错误码，成功分发后为空。 */
    private final String submissionError;

    /**
     * 构建不可修改的评测任务快照，检查必填字段并复制被测版本关联。
     *
     * @param id 评测任务标识。
     * @param request 原始固定请求。
     * @param requestHash 规范请求指纹。
     * @param children 被测版本到控制面任务标识的关联。
     * @param createdAt 评测任务创建时间。
     * @param submissionError 子任务分发失败码。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @JsonCreator
    @Builder
    public EvalRunSnapshot(
            @JsonProperty("id") String id,
            @JsonProperty("request") EvalRunRequest request,
            @JsonProperty("requestHash") String requestHash,
            @JsonProperty("children") Map<String, String> children,
            @JsonProperty("createdAt") OffsetDateTime createdAt,
            @JsonProperty("submissionError") String submissionError) {
        this.id = ContractChecks.text(id, "id");
        this.request = ContractChecks.required(request, "request");
        this.requestHash = ContractChecks.text(requestHash, "requestHash");
        this.children = ContractChecks.map(children, "children");
        this.createdAt = ContractChecks.required(createdAt, "createdAt");
        this.submissionError = submissionError;
    }

    /**
     * 创建没有分发错误的任务快照。
     *
     * @param id 父运行 ID。
     * @param request 固定输入。
     * @param requestHash 输入指纹。
     * @param children 已经关联的子任务。
     * @param createdAt 创建时间。
     */
    public EvalRunSnapshot(
            String id, EvalRunRequest request, String requestHash, Map<String, String> children, OffsetDateTime createdAt) {
        this(id, request, requestHash, children, createdAt, null);
    }
}
