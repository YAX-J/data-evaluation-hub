package com.hub.controlplane.entity.registry;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 本服务拥有的不可变插件登记与可变状态实体。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "project_plugins", autoResultMap = true)
public class PluginEntity {

    /** 业务生成的项目登记标识。 */
    @TableId(value = "id", type = IdType.INPUT)
    private String id;

    /** 所属项目。 */
    private String projectId;

    /** 执行服务名称。 */
    private String executionService;

    /** 插件类型名称。 */
    private String kind;

    /** 稳定插件标识。 */
    private String pluginId;

    /** 冻结插件版本。 */
    private String version;

    /** 插件显示名称。 */
    private String name;

    /** 冻结 JSONB 描述符的文本。 */
    private String descriptor;

    /** 冻结描述符指纹。 */
    private String fingerprint;

    /** 活动或停用状态名称。 */
    private String status;

    /** 乐观锁修订号。 */
    private long revision;

    /** 登记时间。 */
    private OffsetDateTime createdAt;

    /** 状态更新时间。 */
    private OffsetDateTime updatedAt;
}
