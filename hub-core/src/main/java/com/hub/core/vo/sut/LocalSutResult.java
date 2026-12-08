package com.hub.core.vo.sut;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 本地联调端点与评测引擎之间的推理结果契约。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LocalSutResult {

    /** 评测器读取的标准输出。 */
    @NotNull
    private Map<String, Object> output;

    /** 可选的 Agent 工具与检索轨迹。 */
    private List<Map<String, Object>> trace;

    /** 可选的首 Token 毫秒数。 */
    @PositiveOrZero
    private Long ttftMs;

    /** 可选的后续 Token 平均生成间隔。 */
    @PositiveOrZero
    private Double tpotMs;

    /** 可选的实际输入 Token 数。 */
    @PositiveOrZero
    private Long inputTokens;

    /** 可选的实际输出 Token 数。 */
    @PositiveOrZero
    private Long outputTokens;
}
