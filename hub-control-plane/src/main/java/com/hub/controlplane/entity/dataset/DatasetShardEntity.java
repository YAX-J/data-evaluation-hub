package com.hub.controlplane.entity.dataset;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** DatasetShardEntity 的控制面持久化定义。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "dataset_shards", autoResultMap = true)
public class DatasetShardEntity {

    /** 项目隔离标识。 */
    private String projectId;

    /** 当前项目中的固定版本标识。 */
    private String versionId;

    /** 当前版本内的有序分片编号。 */
    @TableId(value = "shard_index", type = IdType.INPUT)
    private int index;

    /** 真实私有对象存储中的分片路径。 */
    private String objectKey;

    /** 对象存储返回的精确版本标识。 */
    private String objectVersionId;

    /** 数据库记录的实际样本数量。 */
    private int sampleCount;

    /** 已经实际写入对象存储的分片字节数。 */
    private long storageBytes;
}
