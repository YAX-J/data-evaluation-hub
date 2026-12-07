package com.hub.controlplane.entity.dataset;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** LeakageMatchEntity 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "dataset_leakage_matches", autoResultMap = true)
public class LeakageMatchEntity {

    /** 项目隔离标识。 */
    private String projectId;

    /** 本项目拥有的真实扫描任务标识。 */
    private String taskId;

    /** 业务生成的标识。 */
    @TableId(value = "sample_id", type = IdType.INPUT)
    private String id;

    /** 固定训练基线中的版本标识。 */
    private String trainingVersionId;

    /** 疑似泄漏来源的训练样本标识，不携带正文。 */
    private String trainingSampleId;

    /** 实际匹配方法的受控名称。 */
    private String method;

    /** 实际算法产生的归一化相似度。 */
    private double similarity;
}
