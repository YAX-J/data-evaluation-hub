package com.hub.core.vo.pipeline;

import com.hub.core.vo.dataset.DatasetSampleVO;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 不写入任务、对象或新版本的有界算子预览。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineDryRunVO {

    /** 最多一百条节点预览结果。 */
    private List<DatasetSampleVO> samples;

    /** 本次有界预览的真实节点统计。 */
    private List<PipelineNodeMetricsVO> nodes;
}
