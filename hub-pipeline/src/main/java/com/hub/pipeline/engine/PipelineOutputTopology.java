package com.hub.pipeline.engine;

import com.hub.core.dto.pipeline.PipelineNode;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/** 正式执行与提交共享的最终输出边界。 */
public final class PipelineOutputTopology {

    /** 工具类不实例化。 */
    private PipelineOutputTopology() {}

    /**
     * 每条产出路径在一个终点结束。后继节点的输出取代此前的脱敏覆盖，最终仅核验各终点的实际算子。
     *
     * @param graph 已校验的冻结图。
     * @return 参与最终汇合的节点，按稳定标识排序。
     */
    public static List<PipelineNode> sinks(PipelineWriteRequest graph) {
        var upstream = graph.getEdges().stream().map(edge -> edge.getSource()).collect(Collectors.toSet());
        return graph.getNodes().stream()
                .filter(node -> !upstream.contains(node.getId()))
                .sorted(Comparator.comparing(PipelineNode::getId))
                .toList();
    }
}
