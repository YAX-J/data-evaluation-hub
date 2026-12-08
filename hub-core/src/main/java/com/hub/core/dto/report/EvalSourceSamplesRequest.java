package com.hub.core.dto.report;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 读取固定评测输入版本的一组样本。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class EvalSourceSamplesRequest {

    /** 来源数据集。 */
    @NotBlank
    @Size(max = 128)
    private String datasetId;

    /** 来源版本。 */
    @NotBlank
    @Size(max = 128)
    private String versionId;

    /** 页内样本标识。 */
    @NotEmpty
    @Size(max = 50)
    private List<@NotBlank @Size(max = 128) String> sampleIds;
}
