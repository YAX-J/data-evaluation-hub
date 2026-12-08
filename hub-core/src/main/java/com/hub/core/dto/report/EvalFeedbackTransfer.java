package com.hub.core.dto.report;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 固定评测来源及可信归因，由控制面重新读取真实样本。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class EvalFeedbackTransfer {

    /** 聚合评测任务。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String evalTaskId;

    /** 来源数据集。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String sourceDatasetId;

    /** 来源不可变发布版本。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String sourceVersionId;

    /** 同项目目标数据集。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String targetDatasetId;

    /** 各难例的样本标识和错误标签。 */
    @NotEmpty
    @Size(max = 40)
    private Map<@NotBlank @Size(max = 128) String, @NotEmpty @Size(max = 8) List<
            @Pattern(regexp = "[A-Z_]{1,40}") String>> tagsBySample;
}
