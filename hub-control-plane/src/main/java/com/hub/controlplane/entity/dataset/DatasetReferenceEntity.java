package com.hub.controlplane.entity.dataset;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** DatasetReferenceEntity 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "dataset_readonly_references", autoResultMap = true)
public class DatasetReferenceEntity {

    /** 业务生成的标识。 */
    @TableId(value = "reference_id", type = IdType.INPUT)
    private String id;

    /** 项目隔离标识。 */
    private String projectId;

    /** 引用来源的项目标识，不代替目标项目权限检查。 */
    private String sourceProjectId;

    /** 经共享白名单校验的固定源数据集。 */
    private String sourceDatasetId;

    /** 经批准且不可变的固定源版本。 */
    private String sourceVersionId;

    /** 通过身份校验的原始创建主体。 */
    private String createdBy;

    /** 数据库记录创建时间，保留 PostgreSQL 时区偏移。 */
    private OffsetDateTime createdAt;
}
