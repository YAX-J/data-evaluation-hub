package com.hub.pipeline.entity.pipeline;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** PipelineShardEntity 的加工服务自有数据库实体。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "pipeline_node_shards", autoResultMap = true)
public class PipelineShardEntity {

    /** 数据库项目隔离标识。 */
    private String projectId;

    /** 本服务持久化的 runId 数据。 */
    private String runId;

    /** 本服务持久化的 nodeId 数据。 */
    private String nodeId;

    /** 本服务持久化的 index 数据。 */
    @TableId(value = "shard_index", type = IdType.INPUT)
    private int index;

    /** 本服务持久化的 objectKey 数据。 */
    private String objectKey;

    /** 本服务持久化的 objectVersionId 数据。 */
    private String objectVersionId;

    /** 本服务持久化的 sampleCount 数据。 */
    private int sampleCount;

    /** 本服务持久化的 storageBytes 数据。 */
    private long storageBytes;
}
