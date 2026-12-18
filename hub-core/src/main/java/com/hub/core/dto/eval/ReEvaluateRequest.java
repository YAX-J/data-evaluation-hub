package com.hub.core.dto.eval;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 同一数据版本重评请求。 */
@Data
public class ReEvaluateRequest {

    /** 新评分套件。 */
    @NotBlank
    @Size(max = 128)
    private String suiteId;
}
