package com.hub.core.dto.pipeline;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 流水线编辑器节点位置，不参与执行顺序判断。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelinePosition {

    /** 编辑器横坐标。 */
    private double x;

    /** 编辑器纵坐标。 */
    private double y;
}
