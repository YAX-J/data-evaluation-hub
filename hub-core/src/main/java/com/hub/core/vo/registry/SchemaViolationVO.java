package com.hub.core.vo.registry;
import lombok.*;
import jakarta.validation.constraints.*;
import com.hub.core.enums.*;
import java.util.*;
import java.time.*;

/** 不包含字段值的配置校验错误。 */
@Data @NoArgsConstructor @AllArgsConstructor @Builder
public class SchemaViolationVO {
    /** 字段路径。 */

    private String path;
    /** 失败约束。 */

    private String keyword;
}
