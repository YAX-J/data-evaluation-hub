package com.hub.core.dto.report;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.Data;

/** 选择评测结果中真实存在的难例并创建回流版本。 */
@Data
public class FeedbackSelectionRequest {

    /** 同项目目标数据集。 */
    @NotBlank
    @Size(max = 128)
    private String datasetId;

    /** 来自当前评测固定数据版本的样本标识。 */
    @NotEmpty
    @Size(max = 40)
    private List<@NotBlank @Size(max = 128) String> sampleIds;

    /** 与选择难例时一致的低分阈值，缺省使用系统默认值。 */
    private Double threshold;
}
