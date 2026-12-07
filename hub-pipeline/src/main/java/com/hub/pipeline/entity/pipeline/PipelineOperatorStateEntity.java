package com.hub.pipeline.entity.pipeline;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 跨批次的轻量状态投影，仅包含摘要、计数或 MinHash 索引。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class PipelineOperatorStateEntity {

    /** 作用域内的状态键摘要。 */
    private String stateKey;

    /** 有界计数或以逗号分隔的哈希指纹。 */
    private String value;

    /** 以逗号分隔的 LSH 桶摘要，精确去重和采样使用空值。 */
    private String bands;
}
