package com.hub.core.vo.eval;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import lombok.Builder;
import lombok.Data;

/** 只读评测套件的公开投影；构造入口冻结字段并复制集合，套件冻结与发布规则由评测引擎执行。 */
@Data
public final class EvalSuiteVO {

    /** 套件标识。 */
    @NotBlank
    private final String id;

    /** 套件名称。 */
    @NotBlank
    private final String name;

    /** 数据集标识。 */
    @NotBlank
    private final String datasetId;

    /** 固定发布版本。 */
    @NotBlank
    private final String datasetVersionId;

    /** 已冻结的评判器标识。 */
    @NotNull
    private final List<String> evaluatorIds;

    /** 指标及 Benchmark 参数。 */
    @NotNull
    private final Map<String, Object> config;

    /** 创建时间。 */
    @NotNull
    private final OffsetDateTime createdAt;

    /**
     * 构建只读套件投影，检查必填字段并复制集合，套件冻结规则由评测引擎执行。
     *
     * @param id 套件标识。
     * @param name 套件名称。
     * @param datasetId 数据集标识。
     * @param datasetVersionId 固定发布版本。
     * @param evaluatorIds 已冻结的评判器标识。
     * @param config 指标及 Benchmark 参数。
     * @param createdAt 创建时间。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @JsonCreator
    @Builder
    public EvalSuiteVO(
            @JsonProperty("id") String id,
            @JsonProperty("name") String name,
            @JsonProperty("datasetId") String datasetId,
            @JsonProperty("datasetVersionId") String datasetVersionId,
            @JsonProperty("evaluatorIds") List<String> evaluatorIds,
            @JsonProperty("config") Map<String, Object> config,
            @JsonProperty("createdAt") OffsetDateTime createdAt) {
        this.id = ContractChecks.text(id, "id");
        this.name = ContractChecks.text(name, "name");
        this.datasetId = ContractChecks.text(datasetId, "datasetId");
        this.datasetVersionId = ContractChecks.text(datasetVersionId, "datasetVersionId");
        this.evaluatorIds = ContractChecks.strings(evaluatorIds, "evaluatorIds");
        this.config = ContractChecks.map(config, "config");
        this.createdAt = ContractChecks.required(createdAt, "createdAt");
    }
}
