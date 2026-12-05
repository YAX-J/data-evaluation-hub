package com.hub.core.vo.task;

import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 仅返回受控 Worker 的领取结果，租约不进入公开任务响应。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskLeaseVO {

    /** 任务状态。 */
    private TaskRunVO task;

    /** 所属项目。 */
    private String projectId;

    /** 本次领取的随机租约凭证。 */
    @ToString.Exclude
    private String leaseToken;

    /** 执行输入，只在内部协议传输。 */
    @ToString.Exclude
    private Map<String, Object> payload;

    /** 领取代次，用于隔离旧 Worker 的对象路径。 */
    private int attempt;
}
