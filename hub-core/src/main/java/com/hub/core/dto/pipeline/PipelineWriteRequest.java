package com.hub.core.dto.pipeline;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 流水线创建及乐观锁编辑请求。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineWriteRequest {

    /** 流水线名称。 */
    @NotBlank
    @Size(max = 200)
    private String name;

    /** 流水线说明。 */
    @NotNull
    @Size(max = 4000)
    private String description;

    /** 待验证的节点定义。 */
    @Valid
    @NotNull
    @Size(min = 1, max = 32)
    private List<PipelineNode> nodes;

    /** 待验证的连线定义。 */
    @Valid
    @NotNull
    @Size(max = 128)
    private List<PipelineEdge> edges;

    /** 编辑时必须提供的原修订号，创建时为空。 */
    @Positive
    private Long expectedRevision;
}
