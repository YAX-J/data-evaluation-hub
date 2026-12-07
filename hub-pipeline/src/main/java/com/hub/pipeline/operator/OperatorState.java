package com.hub.pipeline.operator;

import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.pipeline.entity.pipeline.PipelineOperatorStateEntity;
import com.hub.pipeline.mapper.pipeline.PipelineRunMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 单节点批次的待提交状态，预览只使用本地内存。 */
public final class OperatorState {

    /** 约束候选读取和后续相似度复核的内存及计算成本。 */
    private static final int MAX_CANDIDATES = 128;

    /** 当前批次待提交的变更。 */
    private final Map<String, PipelineOperatorStateEntity> writes = new LinkedHashMap<>();

    /** 正式执行数据库，预览为空。 */
    private final PipelineRunMapper mapper;

    /** 当前项目。 */
    private final String projectId;

    /** 当前运行。 */
    private final String runId;

    /** 当前节点。 */
    private final String nodeId;

    /** 创建无需持久化的有界预览状态。 */
    public OperatorState() {
        this(null, null, null, null);
    }

    /**
     * 创建仅访问当前运行节点的状态视图。
     *
     * @param mapper 本服务的运行 Mapper。
     * @param projectId 已授权项目。
     * @param runId 当前运行。
     * @param nodeId 当前冻结节点。
     */
    public OperatorState(
            PipelineRunMapper mapper,
            String projectId,
            String runId,
            String nodeId) {
        this.mapper = mapper;
        this.projectId = projectId;
        this.runId = runId;
        this.nodeId = nodeId;
    }

    /**
     * 读取计数或已见标记，当前批次变更优先。
     *
     * @param key 分区限定的状态键摘要。
     * @return 当前值，未写入时为空。
     */
    public String get(String key) {
        var staged = writes.get(key);

        if (staged != null) {
            return staged.getValue();
        }

        return mapper == null ? null : mapper.operatorValue(projectId, runId, nodeId, key);
    }

    /**
     * 暂存新状态，等待检查点事务持久化。
     *
     * @param key 状态键摘要。
     * @param value 有界状态。
     * @param bands 可选 LSH 桶摘要。
     */
    public void put(
            String key,
            String value,
            List<String> bands) {
        writes.put(key, new PipelineOperatorStateEntity(key, value, String.join(",", bands)));
    }

    /**
     * 查询命中任一 LSH 桶的已保留样本指纹，不读取原始文本。
     *
     * @param bands 当前样本的 LSH 桶。
     * @return 有界候选指纹。
     */
    public List<String> candidates(List<String> bands) {
        var result = new ArrayList<String>();

        if (mapper != null) {
            result.addAll(
                    mapper.operatorCandidates(
                            projectId, runId, nodeId, String.join(",", bands), MAX_CANDIDATES + 1));
        }
        for (var staged : writes.values()) {
            if (List.of(staged.getBands().split(",")).stream().anyMatch(bands::contains)) {
                result.add(staged.getValue());
            }
        }
        if (result.size() > MAX_CANDIDATES) {
            throw new HubException(ErrorCode.INVALID_PAYLOAD, "PIPELINE_NEAR_CANDIDATE_LIMIT");
        }

        return result;
    }

    /**
     * 导出本批次唯一键变更。
     *
     * @return 用于检查点事务的状态集合。
     */
    public List<PipelineOperatorStateEntity> writes() {
        return List.copyOf(writes.values());
    }
}
