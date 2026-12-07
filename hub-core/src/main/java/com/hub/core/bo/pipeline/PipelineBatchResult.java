package com.hub.core.bo.pipeline;

import com.hub.core.model.DataSample;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 单次有界算子调用结果及过滤计数。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineBatchResult {

    /** 真实算子输出的不可变样本。 */
    private List<DataSample> samples;

    /** 逐条空输出或批量过滤的真实数量。 */
    private long filteredCount;
}
