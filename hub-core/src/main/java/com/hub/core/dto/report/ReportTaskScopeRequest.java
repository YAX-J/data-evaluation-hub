package com.hub.core.dto.report;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 批量查询同项目推理任务的受限请求。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReportTaskScopeRequest {

    /** 单次任务状态查询的最大批量。 */
    public static final int MAX_TASK_IDS = 256;

    /** 待验证的真实异步任务标识。 */
    @NotEmpty
    @Size(max = MAX_TASK_IDS)
    private List<@NotBlank @Size(max = 128) String> taskIds;
}
