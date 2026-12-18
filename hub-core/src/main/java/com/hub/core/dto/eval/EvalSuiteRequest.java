package com.hub.core.dto.eval;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import lombok.Data;

/** 将发布版本、已审计评判器与参数绑定为不可变套件。 */
@Data
public class EvalSuiteRequest {

    /** 套件名称。 */
    @NotBlank
    @Size(max = 200)
    private String name;

    /** 所属项目数据集。 */
    @NotBlank
    @Size(max = 128)
    private String datasetId;

    /** 固定数据集版本。 */
    @NotBlank
    @Size(max = 128)
    private String datasetVersionId;

    /** 运行时或项目登记评判器标识。 */
    @NotEmpty
    @Size(max = 20)
    private List<@NotBlank @Size(max = 128) String> evaluatorIds;

    /** Benchmark 及每个指标的独立配置。 */
    private Map<String, Object> config = Map.of();

    /** 受控模板名，与版本同时填写。 */
    @Pattern(regexp = "[A-Za-z0-9_-]{1,64}")
    private String taskTemplateId;

    /** 完整版本。 */
    @Pattern(regexp = "[A-Za-z0-9_.+-]{1,64}")
    private String taskTemplateVersion;

    /** 选填预检目标，未指定目标的通用套件在提交时校验。 */
    @Size(max = 8)
    private List<@NotBlank @Size(max = 128) String> sutIds = List.of();
}
