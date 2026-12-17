package com.hub.core.dto.pipeline;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 流水线算子节点契约，图及插件校验由加工服务执行。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelineNode {

    /** 图内唯一节点标识。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String id;

    /** 本项目算子登记记录 ID（POST /plugins 返回的 id，通常为 UUID），不可填运行时标识如 hub.normalize.text。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9_-]{1,128}")
    private String pluginId;

    /** 节点显示名称。 */
    @NotBlank
    @Size(max = 100)
    private String label;

    /** 仅用于画布展示的位置。 */
    @Valid
    @NotNull
    private PipelinePosition position;

    /** 不含模型秘密的固定算子参数。 */
    @NotNull
    private Map<String, Object> config;
}
