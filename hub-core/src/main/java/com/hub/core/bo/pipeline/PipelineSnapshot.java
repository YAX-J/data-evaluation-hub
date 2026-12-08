package com.hub.core.bo.pipeline;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.util.ContractChecks;
import com.hub.core.vo.registry.PluginVO;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import lombok.Builder;
import lombok.Data;

/** 加工运行快照数据载体；提交后冻结图与已登记部署契约，数据库同时以触发器保护已存快照。 */
@Data
public final class PipelineSnapshot {

    /** 提交时冻结的图与修订号。 */
    @NotNull
    private final PipelineWriteRequest definition;

    /** 按节点标识冻结的已登记部署契约。 */
    @NotNull
    private final Map<String, PluginVO> plugins;

    /**
     * 构建不可修改的加工运行快照，检查必填字段并复制按节点冻结的部署契约。
     *
     * @param definition 提交时冻结的图与修订号。
     * @param plugins 按节点标识冻结的已登记部署契约。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    @JsonCreator
    @Builder
    public PipelineSnapshot(
            @JsonProperty("definition") PipelineWriteRequest definition,
            @JsonProperty("plugins") Map<String, PluginVO> plugins) {
        this.definition = ContractChecks.required(definition, "definition");
        this.plugins = ContractChecks.map(plugins, "plugins");
    }
}
