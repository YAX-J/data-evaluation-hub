package com.hub.core.vo.registry;

import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 实际配置校验结果。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SchemaValidationVO {

    /** 是否通过。 */
    private boolean valid;

    /** 安全错误位置。 */
    private List<SchemaViolationVO> violations;
}
