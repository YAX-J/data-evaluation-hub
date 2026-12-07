package com.hub.core.dto.dataset;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 在当前项目建立固定批准版本的只读引用。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DatasetReferenceRequest {

    /** 源项目。 */
    @NotBlank
    @Size(max = 128)
    private String sourceProjectId;

    /** 源数据集。 */
    @NotBlank
    @Size(max = 128)
    private String sourceDatasetId;

    /** 批准源版本。 */
    @NotBlank
    @Size(max = 128)
    private String sourceVersionId;
}
