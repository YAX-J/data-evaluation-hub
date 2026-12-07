package com.hub.controlplane.entity.dataset;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** DatasetSampleIndexEntity 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "dataset_sample_index", autoResultMap = true)
public class DatasetSampleIndexEntity {

    /** 项目隔离标识。 */
    private String projectId;

    /** 当前项目中的固定版本标识。 */
    private String versionId;

    /** 版本内唯一的业务样本标识。 */
    @TableId(value = "sample_id", type = IdType.INPUT)
    private String sampleId;

    /** 样本在完整版本中的零基逻辑序号。 */
    private long ordinal;

    /** TRAIN、EVAL 或 GOLD 分区名称，保持数据库约束。 */
    private String split;

    /** 不可变样本或版本的规范化内容摘要。 */
    private String contentHash;

    /** 当前版本内的有序分片编号。 */
    private int shardIndex;

    /** 样本在所属分片中的零基行号。 */
    private int rowIndex;
}
