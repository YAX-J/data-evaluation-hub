package com.hub.core.dto.sut;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 由评测服务绑定版本发起的内部任务提交。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class InferenceSubmission {

    /** 经评测服务确认的请求。 */
    @Valid
    @NotNull
    private InferenceRunRequest run;

    /** 经评测服务登记绑定的可选凭证引用。 */
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String credentialRef;

    /** 经评测服务计算的固定被测版本配置指纹。 */
    @NotBlank
    @Pattern(regexp = "[0-9a-f]{64}")
    private String configHash;

    /** 可选的评测套件版本标识。 */
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String suiteId;

    /** 同一套件评测的聚合任务标识。 */
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String evalRunId;

    /** 套件自定义取样百分比，省略时按普通推理约定处理。 */
    @jakarta.validation.constraints.Min(1)
    @jakarta.validation.constraints.Max(100)
    private Integer samplePercent;

    /**
     * 保留普通推理提交契约。
     *
     * @param run 真实推理请求。
     * @param credentialRef 项目凭证引用。
     * @param configHash 固定被测配置。
     */
    public InferenceSubmission(InferenceRunRequest run, String credentialRef, String configHash) {
        this(run, credentialRef, configHash, null, null, null);
    }
}
