package com.hub.core.bo.dataset;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 不可变版本所引用的对象分片元数据。 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class DatasetShard {

    /** 版本内连续的分片序号。 */
    private int index;

    /** 受控私有对象键。 */
    private String objectKey;

    /** S3 精确版本标识，避免读取后续覆盖版本。 */
    private String objectVersionId;

    /** 分片内样本数量。 */
    private int sampleCount;

    /** 实际对象字节数。 */
    private long storageBytes;
}
