package com.hub.controlplane.entity.dataset;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** LineageNodeProjection 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LineageNodeProjection {

    /** 当前项目中的固定版本标识。 */
    private String versionId;

    /** 资产、分支或标签的显示名称。 */
    private String name;

    /** 业务指定的版本名称。 */
    private String version;
}
