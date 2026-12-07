package com.hub.controlplane.entity.dataset;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** DatasetReviewEntity 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "dataset_reviews", autoResultMap = true)
public class DatasetReviewEntity {

    /** 业务生成的标识。 */
    @TableId(value = "review_id", type = IdType.INPUT)
    private String id;

    /** 项目隔离标识。 */
    private String projectId;

    /** 当前项目中的固定版本标识。 */
    private String versionId;

    /** 通过项目权限校验的真实审核主体。 */
    private String reviewedBy;

    /** 管理员人工隐私复核是否通过。 */
    private boolean privacyPassed;

    /** 管理员人工防泄漏复核是否通过。 */
    private boolean leakagePassed;

    /** 人工复核或审批的依据。 */
    private String reason;
}
