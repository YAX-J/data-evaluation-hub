package com.hub.core.vo.eval;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.Data;

/** 只读评测套件的公开投影。 */
@Data
@Builder
public class EvalSuiteVO {

    /** 套件标识。 */
    private String id;

    /** 套件名称。 */
    private String name;

    /** 数据集标识。 */
    private String datasetId;

    /** 固定发布版本。 */
    private String datasetVersionId;

    /** 已冻结的评判器标识。 */
    private List<String> evaluatorIds;

    /** 指标及 Benchmark 参数。 */
    private Map<String, Object> config;

    /** 创建时间。 */
    private OffsetDateTime createdAt;
}
