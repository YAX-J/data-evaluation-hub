package com.hub.core.vo.eval;

import com.hub.core.enums.TaskStatus;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 恢复评测关联所需的最小推理任务观测。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class EvalChildObservation {

    /** 真实推理任务标识。 */
    private String id;

    /** 冻结的父评测标识。 */
    private String parentId;

    /** 固定被测版本。 */
    private String targetId;

    /** 任务原始提交者。 */
    private String subject;

    /** 控制面主体域内的任务幂等键。 */
    private String requestKey;

    /** 控制面的真实执行状态。 */
    private TaskStatus status;
}
