package com.hub.core.dto.dataset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 分支或标签绑定请求。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DatasetRefRequest {

    /** 受控分支或标签名称。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,79}")
    private String name;

    /** 目标已发布版本。 */
    @NotBlank
    private String versionId;

    /** 移动已有分支时必须提供旧目标。 */
    private String expectedVersionId;
}
