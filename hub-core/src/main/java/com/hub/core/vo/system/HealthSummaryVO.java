package com.hub.core.vo.system;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 面向已认证用户的真实服务健康聚合。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class HealthSummaryVO {

    /** UP、DEGRADED 或 DOWN。 */
    private String status;

    /** 构建版本，源码启动尚无构建信息时标记 development。 */
    private String version;

    /** 实际检查到的组件状态。 */
    private List<HealthComponentVO> components;
}
