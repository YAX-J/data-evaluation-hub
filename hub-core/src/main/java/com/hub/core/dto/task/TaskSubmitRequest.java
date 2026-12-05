package com.hub.core.dto.task;

import com.hub.core.enums.TaskType;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 任务提交契约；预算为上界，执行与权限判断留在控制面。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskSubmitRequest {

    /** 真实任务类型。 */
    @NotNull
    private TaskType type;

    /** 任务显示名称。 */
    @NotBlank
    @Size(max = 200)
    private String name;

    /** 只包含资源引用和配置的任务输入，不得包含凭证秘密。 */
    @NotNull
    private Map<String, Object> payload;

    /** 新增存储预算上界。 */
    @NotNull
    @Min(0)
    private Long storageBytes;

    /** Token 预算上界。 */
    @NotNull
    @Min(0)
    private Long tokens;
}
