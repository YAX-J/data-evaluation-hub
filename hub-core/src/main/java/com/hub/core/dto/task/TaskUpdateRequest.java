package com.hub.core.dto.task;

import com.hub.core.enums.TaskStatus;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 受租约保护的心跳、断点及终态回报。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskUpdateRequest {

    /** 当前领取凭证。 */
    @NotBlank
    @ToString.Exclude
    private String leaseToken;

    /** 回报 RUNNING、PAUSED 或任务终态。 */
    @NotNull
    private TaskStatus status;

    /** 累计完成比例。 */
    @NotNull
    @Min(0)
    @Max(100)
    private Integer progress;

    /** 完整的最新断点。 */
    @NotNull
    private Map<String, Object> checkpoint;

    /** 累计实际存储用量。 */
    @NotNull
    @Min(0)
    private Long storageBytes;

    /** 累计实际 Token 用量。 */
    @NotNull
    @Min(0)
    private Long tokens;

    /** 累计费用。 */
    @NotNull
    @DecimalMin("0")
    private BigDecimal cost;

    /** 安全失败原因代码或行号，不得传入样本正文。 */
    @Size(max = 300)
    private String error;
}
