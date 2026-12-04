package com.hub.core.vo.registry;

import com.hub.core.enums.ManagedStatus;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginExecutionService;
import com.hub.core.enums.PluginKind;
import java.time.OffsetDateTime;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 项目插件登记快照及启停修订。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PluginVO {

    /** 项目登记引用。 */
    private String id;

    /** 执行服务。 */
    private PluginExecutionService executionService;

    /** 运行时标识。 */
    private String pluginId;

    /** 实现版本。 */
    private String version;

    /** 名称。 */
    private String name;

    /** 说明。 */
    private String description;

    /** 类型。 */
    private PluginKind kind;

    /** 能力。 */
    private PluginCapability capability;

    /** 不可变配置快照。 */
    private Map<String, Object> configSchema;

    /** 登记指纹。 */
    private String fingerprint;

    /** 状态。 */
    private ManagedStatus status;

    /** 修订号。 */
    private long revision;

    /** 登记时间。 */
    private OffsetDateTime createdAt;

    /** 修改时间。 */
    private OffsetDateTime updatedAt;
}
