package com.hub.core.dto.pipeline;

import jakarta.validation.constraints.NotNull;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 服务间节点配置校验载荷，避免公开只写 DTO 在 Feign 编码时丢失参数。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PipelinePluginValidationRequest {

    /** 只向控制面发送的真实算子参数。 */
    @NotNull
    @ToString.Exclude
    private Map<String, Object> parameters;
}
