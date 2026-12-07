package com.hub.core.dto.pipeline;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 流水线有向连线契约，不在核心模块执行图算法。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineEdge {

    /** 图内唯一连线标识。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String id;

    /** 上游节点标识。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String source;

    /** 下游节点标识。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String target;
}
