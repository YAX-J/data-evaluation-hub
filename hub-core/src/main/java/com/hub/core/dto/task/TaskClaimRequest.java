package com.hub.core.dto.task;

import com.hub.core.enums.TaskType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 内部 Worker 领取请求；内部服务认证通过后才可使用。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskClaimRequest {

    /** 部署实例标识。 */
    @NotBlank
    @Size(max = 128)
    private String workerId;

    /** 本 Worker 可执行的任务类型。 */
    @NotEmpty
    @Size(max = 4)
    private List<TaskType> types;
}
