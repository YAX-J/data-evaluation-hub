package com.hub.core.vo.dataset;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import lombok.Builder;
import lombok.Data;

/** 完整上下游血缘查询结果。 */
@Data
public final class LineageGraphVO {

    /** 完整节点清单。 */
    private final List<LineageNodeVO> nodes;

    /** 完整边清单。 */
    private final List<LineageEdgeVO> edges;

    /**
     * 构建完整上下游血缘查询结果。
     *
     * @param nodes 完整节点清单。
     * @param edges 完整边清单。
     */
    @Builder
    @JsonCreator
    public LineageGraphVO(
            @JsonProperty("nodes") List<LineageNodeVO> nodes,
            @JsonProperty("edges") List<LineageEdgeVO> edges) {
        this.nodes = List.copyOf(nodes);
        this.edges = List.copyOf(edges);
    }
}
