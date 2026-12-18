package com.hub.core.dto.eval;

import java.util.Map;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 只读模板投影预览。 */
@Data
public class TemplatePreviewRequest {

    /** 模板标识。 */
    @NotBlank
    @Size(max = 64)
    private String taskTemplateId;

    /** 模板版本。 */
    @NotBlank
    @Size(max = 64)
    private String taskTemplateVersion;

    /** 单条样本。 */
    @NotEmpty
    @Size(max = 128)
    private Map<String, Object> payload;
}
