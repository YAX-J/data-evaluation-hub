package com.hub.pipeline.entity.pipeline;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** PipelineRunEntity 的加工服务自有数据库实体。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "pipeline_runs", autoResultMap = true)
public class PipelineRunEntity {

    /** 业务层生成的固定标识。 */
    @TableId(value = "run_id", type = IdType.INPUT)
    private String id;

    /** 数据库项目隔离标识。 */
    private String projectId;

    /** 本服务持久化的 pipelineId 数据。 */
    private String pipelineId;

    /** 本服务持久化的 requestedBy 数据。 */
    private String requestedBy;

    /** 本服务持久化的 idempotencyKey 数据。 */
    private String idempotencyKey;

    /** 本服务持久化的 requestHash 数据。 */
    private String requestHash;

    /** 提交后不可修改的完整图与插件快照 JSON。 */
    private String definitionSnapshot;

    /** 本服务持久化的 inputVersionIds 数据。 */
    private String inputVersionIds;

    /** 本服务持久化的 split 数据。 */
    private String split;

    /** 本服务持久化的 status 数据。 */
    private String status;

    /** 本服务持久化的 progress 数据。 */
    private int progress;

    /** 本服务持久化的 outputVersionId 数据。 */
    private String outputVersionId;

    /** 不含样本载荷的节点断点 JSON。 */
    private String checkpoint;

    /** 本服务持久化的 errorCode 数据。 */
    private String errorCode;

    /** 本服务持久化的 errorMessage 数据。 */
    private String errorMessage;

    /** 本服务持久化的 createdAt 数据。 */
    private OffsetDateTime createdAt;

    /** 控制面预算任务的稳定绑定。 */
    private String taskId;

    /** 不可更改的提交输入与预算 JSON。 */
    private String requestPayload;

    /** 当前租约代次，拒绝旧 Worker 写入。 */
    private int ownerAttempt;
}
