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

/** DatasetVersionEntity 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "dataset_versions", autoResultMap = true)
public class DatasetVersionEntity {

    /** 业务生成的标识。 */
    @TableId(value = "version_id", type = IdType.INPUT)
    private String id;

    /** 项目隔离标识。 */
    private String projectId;

    /** 当前项目拥有的数据集标识。 */
    private String datasetId;

    /** 业务指定的版本名称。 */
    private String version;

    /** 不可变样本或版本的规范化内容摘要。 */
    private String contentHash;

    /** 数据库保存的受控状态名称。 */
    private String status;

    /** 数据库记录的实际样本数量。 */
    private long sampleCount;

    /** 训练分区的完整样本数量。 */
    private long trainCount;

    /** 评测分区的完整样本数量。 */
    private long evalCount;

    /** 金标分区的完整样本数量。 */
    private long goldCount;

    /** 当前版本隐私复核状态，发布与共享继续受数据库约束保护。 */
    private String privacyStatus;

    /** 当前版本的防泄漏结论，自动扫描绑定后不可用人工结果覆盖。 */
    private String leakageStatus;

    /** 数据库记录创建时间，保留 PostgreSQL 时区偏移。 */
    private OffsetDateTime createdAt;

    /** 源对象及全部分片完成提交后才置为真。 */
    private boolean importComplete;

    /** 创建草稿时绑定且不可更换的真实导入任务。 */
    private String importTaskId;

    /** 完整导入清单的受控对象定位。 */
    private String storageUri;

    /** 数据契约的 JSONB 文本，通过显式数据库 cast 写入。 */
    private String schemaJson;

    /** 数据库!modality字段。 */
    @TableField(exist = false)
    private String modality;

    /** 数据库!parents字段。 */
    @TableField(exist = false)
    private String parents;
}
