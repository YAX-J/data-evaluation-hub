package com.hub.core.vo.registry;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 不包含字段值的配置校验错误。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SchemaViolationVO {

    /** 字段路径。 */
    private String path;

    /** 失败约束。 */
    private String keyword;
}
