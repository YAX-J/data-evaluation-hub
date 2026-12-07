package com.hub.controlplane.entity.dataset;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** SharingRequestEntity 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "dataset_sharing_requests", autoResultMap = true)
public class SharingRequestEntity {

    /** 业务生成的标识。 */
    @TableId(value = "request_id", type = IdType.INPUT)
    private String id;

    /** 项目隔离标识。 */
    private String projectId;

    /** 当前项目拥有的数据集标识。 */
    private String datasetId;

    /** 当前项目中的固定版本标识。 */
    private String versionId;

    /** 本次申请期望的 SHARED 或 PUBLIC 可见性。 */
    private String targetVisibility;

    /** 提交共享申请时冻结的资产可见性。 */
    private String expectedVisibility;

    /** 数据库保存的受控状态名称。 */
    private String status;

    /** 通过会话身份确认的共享申请主体。 */
    private String requestedBy;

    /** 人工复核或审批的依据。 */
    private String reason;

    /** 数据库记录创建时间，保留 PostgreSQL 时区偏移。 */
    private OffsetDateTime createdAt;
}
