package com.hub.core.vo.system;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 健康聚合中的单个真实组件状态，不暴露连接参数或内部异常。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class HealthComponentVO {

    /** 组件名称。 */
    private String name;

    /** UP、DOWN 或未配置时的 UNKNOWN。 */
    private String status;

    /** 可选安全说明，未知时返回空值。 */
    private String detail;
}
