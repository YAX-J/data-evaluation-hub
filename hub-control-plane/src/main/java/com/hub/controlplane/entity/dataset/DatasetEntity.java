package com.hub.controlplane.entity.dataset;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** DatasetEntity 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "datasets", autoResultMap = true)
public class DatasetEntity {

    /** 业务生成的标识。 */
    @TableId(value = "dataset_id", type = IdType.INPUT)
    private String id;

    /** 项目隔离标识。 */
    private String projectId;

    /** 资产、分支或标签的显示名称。 */
    private String name;

    /** 面向用户的资产说明。 */
    private String description;

    /** 数据模态名称，与 PostgreSQL 字符串约束一致。 */
    private String modality;

    /** 资产当前可见性，公开或跨项目共享仍需审批。 */
    private String visibility;

    /** 最后活动时间，保持数据库时区信息。 */
    private OffsetDateTime updatedAt;

    /** 数据库!latest_version字段。 */
    @TableField(exist = false)
    private String latestVersion;

    /** 数据库!latest_samples字段。 */
    @TableField(exist = false)
    private long latestSamples;
}
