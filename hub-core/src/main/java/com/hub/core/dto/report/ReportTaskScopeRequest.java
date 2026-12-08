package com.hub.core.dto.report;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 批量查询同项目已完成的推理子任务。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReportTaskScopeRequest {

    /** 待验证的真实异步任务标识。 */
    @NotEmpty
    @Size(max = 256)
    private List<@NotBlank @Size(max = 128) String> taskIds;
}
