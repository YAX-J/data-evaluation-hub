package com.hub.core.bo.pipeline;

import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 流水线恢复使用的元数据检查点。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineCheckpoint {

    /** 图内节点的有界进度映射。 */
    private Map<String, PipelineNodeState> nodes;
}
