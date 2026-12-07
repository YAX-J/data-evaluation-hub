package com.hub.core.vo.pipeline;

import com.hub.core.dto.pipeline.PipelineEdge;
import com.hub.core.dto.pipeline.PipelineNode;
import java.time.OffsetDateTime;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 流水线定义视图，运行另行冻结完整定义。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineVO {

    /** 流水线标识。 */
    private String id;

    /** 名称。 */
    private String name;

    /** 说明。 */
    private String description;

    /** 当前可编辑节点。 */
    private List<PipelineNode> nodes;

    /** 当前连线。 */
    private List<PipelineEdge> edges;

    /** 当前乐观锁修订号。 */
    private long revision;

    /** 最后更新时间。 */
    private OffsetDateTime updatedAt;
}
