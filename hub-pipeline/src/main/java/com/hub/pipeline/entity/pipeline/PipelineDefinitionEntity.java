package com.hub.pipeline.entity.pipeline;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** PipelineDefinitionEntity 的加工服务自有数据库实体。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "pipeline_definitions", autoResultMap = true)
public class PipelineDefinitionEntity {

    /** 业务层生成的固定标识。 */
    @TableId(value = "pipeline_id", type = IdType.INPUT)
    private String id;

    /** 数据库项目隔离标识。 */
    private String projectId;

    /** 本服务持久化的 name 数据。 */
    private String name;

    /** 本服务持久化的 description 数据。 */
    private String description;

    /** 本服务持久化的 definition 数据。 */
    private String definition;

    /** 本服务持久化的 revision 数据。 */
    private long revision;

    /** 本服务持久化的 createdAt 数据。 */
    private OffsetDateTime createdAt;

    /** 本服务持久化的 updatedAt 数据。 */
    private OffsetDateTime updatedAt;
}
