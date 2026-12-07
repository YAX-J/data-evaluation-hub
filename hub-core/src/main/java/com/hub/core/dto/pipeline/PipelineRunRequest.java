package com.hub.core.dto.pipeline;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 真实流水线运行输入与预算，不接受客户端主体或任意对象路径。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineRunRequest {

    /** 本项目已发布输入所属数据集，也是新产出版本所属资产。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String datasetId;

    /** 固定输入版本标识。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String datasetVersionId;

    /** 本次新版本最大存储预算，默认一百 MiB。 */
    @Positive
    @Max(1073741824)
    private Long storageBytes;

    /** 模型 Token 预占上界，省略时不预占。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Min(0)
    @Max(5000000)
    private Long tokenBudget;

    /**
     * 兼容无需模型预算的已有调用及请求快照。
     *
     * @param datasetId 输入数据集。
     * @param datasetVersionId 已发布版本。
     * @param storageBytes 新版本最大字节数。
     */
    public PipelineRunRequest(
            String datasetId,
            String datasetVersionId,
            Long storageBytes) {
        this(datasetId, datasetVersionId, storageBytes, null);
    }
}
