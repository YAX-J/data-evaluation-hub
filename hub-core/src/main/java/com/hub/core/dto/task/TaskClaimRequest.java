package com.hub.core.dto.task;

import com.hub.core.enums.TaskType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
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

    /** 可选固定的载荷类型，用于匹配正式执行入口生成的任务。 */
    @Pattern(regexp = "[a-z0-9-]{1,64}")
    private String payloadKind;

    /**
     * 为既有 Worker 保留仅按类型领取的协议。
     *
     * @param workerId 实例标识。
     * @param types 支持的任务类型。
     */
    public TaskClaimRequest(String workerId, List<TaskType> types) {
        this(workerId, types, null);
    }
}
