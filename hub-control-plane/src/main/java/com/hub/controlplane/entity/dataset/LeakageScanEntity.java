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

/** LeakageScanEntity 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "dataset_leakage_scans", autoResultMap = true)
public class LeakageScanEntity {

    /** 项目隔离标识。 */
    private String projectId;

    /** 本项目拥有的真实扫描任务标识。 */
    @TableId(value = "task_id", type = IdType.INPUT)
    private String taskId;

    /** 当前项目中的固定版本标识。 */
    private String versionId;

    /** 扫描提交时冻结的候选版本内容指纹。 */
    private String candidateHash;

    /** 按固定顺序计算的完整训练基线摘要。 */
    private String baselineFingerprint;

    /** 当前扫描冻结的连续词元窗口大小。 */
    private int ngramSize;

    /** 扫描提交时冻结的疑似匹配阈值。 */
    private double similarityThreshold;

    /** 本次扫描冻结的最大允许污染比例。 */
    private double maxPollutionRate;

    /** 当前候选版本待比较的样本总数。 */
    private long candidateCount;

    /** 已完整比较并提交检查点的候选数量。 */
    private long scannedCount;

    /** 数据库保存的受控状态名称。 */
    private String status;

    /** 数据库记录创建时间，保留 PostgreSQL 时区偏移。 */
    private OffsetDateTime createdAt;

    /** 扫描结论冻结时间；未完成时为空。 */
    private OffsetDateTime completedAt;

    /** 数据库!matched_count字段。 */
    @TableField(exist = false)
    private long matchedCount;
}
