package com.hub.pipeline.converter.pipeline;

import com.hub.core.bo.pipeline.PipelineCheckpoint;
import com.hub.core.bo.pipeline.PipelineSnapshot;
import com.hub.core.dto.pipeline.PipelineRunRequest;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.vo.pipeline.PipelineNodeMetricsVO;
import com.hub.core.vo.pipeline.PipelineRunVO;
import com.hub.core.vo.pipeline.PipelineVO;
import com.hub.pipeline.entity.pipeline.PipelineDefinitionEntity;
import com.hub.pipeline.entity.pipeline.PipelineRunEntity;
import com.hub.pipeline.service.pipeline.PipelineJson;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 加工服务自有实体与核心契约转换，不让 ORM 注解进入公共对象。 */
@Component
@RequiredArgsConstructor
public class PipelineConverter {

    /** 固定类型元数据恢复。 */
    private final PipelineJson json;

    /**
     * 恢复当前可编辑定义及数据库修订。
     *
     * @param entity 当前项目定义实体。
     * @return 页面视图。
     */
    public PipelineVO view(PipelineDefinitionEntity entity) {
        var definition = json.read(entity.getDefinition(), PipelineWriteRequest.class);
        return new PipelineVO(
                entity.getId(),
                entity.getName(),
                entity.getDescription(),
                definition.getNodes(),
                definition.getEdges(),
                entity.getRevision(),
                entity.getUpdatedAt());
    }

    /**
     * 恢复独立于最新定义的冻结运行名称和真实节点统计。
     *
     * @param entity 持久化运行。
     * @return 运行视图。
     */
    public PipelineRunVO run(PipelineRunEntity entity) {
        var snapshot = json.read(entity.getDefinitionSnapshot(), PipelineSnapshot.class);
        var checkpoint = json.read(entity.getCheckpoint(), PipelineCheckpoint.class);

        return new PipelineRunVO(
                entity.getId(),
                snapshot.getDefinition().getName(),
                entity.getStatus(),
                entity.getProgress(),
                entity.getCreatedAt(),
                entity.getErrorCode(),
                entity.getOutputVersionId(),
                entity.getTaskId(),
                metrics(checkpoint),
                json.read(entity.getRequestPayload(), PipelineRunRequest.class).getDatasetId());
    }

    /**
     * 将有界检查点映射为真实累计统计，按节点标识稳定排序。
     *
     * @param checkpoint 当前检查点。
     * @return 无原始载荷的统计页。
     */
    public List<PipelineNodeMetricsVO> metrics(PipelineCheckpoint checkpoint) {
        if (checkpoint.getNodes() == null) {
            return List.of();
        }
        return checkpoint.getNodes().entrySet().stream()
                .filter(entry -> !entry.getKey().equals("__output"))
                .sorted(Map.Entry.comparingByKey())
                .map(
                        entry -> {
                            var value = entry.getValue();
                            return new PipelineNodeMetricsVO(
                                    entry.getKey(),
                                    value.getInputCount(),
                                    value.getOutputCount(),
                                    value.getFilteredCount(),
                                    value.getElapsedMillis(),
                                    value.getStatus(),
                                    value.getTokens());
                        })
                .toList();
    }
}
