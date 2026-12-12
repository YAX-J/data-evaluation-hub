package com.hub.core.dto.report;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 按项目内源评测和当前页样本批量核对回流结果。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class FeedbackLookupRequest {

    /** 源评测任务。 */
    @NotBlank
    @Size(max = 128)
    private String evalTaskId;

    /** 样本标识到旧版收据的映射，无旧收据时值为空字符串。 */
    @NotEmpty
    @Size(max = 50)
    private Map<@NotBlank @Size(max = 128) String, @NotNull @Size(max = 128) String> samples;
}
