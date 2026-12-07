package com.hub.core.bo.dataset;

import com.hub.core.enums.DataSplit;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 分页和 Diff 使用的轻量样本目录，不携带原始载荷。 */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class DatasetSampleIndex {

    /** 稳定样本标识。 */
    private String sampleId;

    /** 版本内输入顺序。 */
    private long ordinal;

    /** 数据分区。 */
    private DataSplit split;

    /** 规范化样本内容摘要。 */
    private String contentHash;

    /** 所属 Parquet 分片序号。 */
    private int shardIndex;

    /** 分片内行位置。 */
    private int rowIndex;
}
