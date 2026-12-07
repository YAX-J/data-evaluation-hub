package com.hub.pipeline.engine;

import com.hub.core.bo.pipeline.PipelineSnapshot;
import com.hub.core.dto.pipeline.PipelineNode;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.vo.dataset.DatasetSampleVO;
import com.hub.core.vo.pipeline.PipelineDryRunVO;
import com.hub.core.vo.pipeline.PipelineNodeMetricsVO;
import com.hub.pipeline.contract.DataSampleService;
import com.hub.pipeline.service.pipeline.PipelineDagValidator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 本地流式执行器的有界预览入口，正式运行由同一算子运行器及持久化 IO 驱动。 */
@Service
@RequiredArgsConstructor
public class LocalPipelineExecutor {

    /** 唯一服务端图规则。 */
    private final PipelineDagValidator dag;

    /** 同时用于预览与持久化运行的真实算子。 */
    private final PipelineOperatorRunner operators;

    /** 输入规范化。 */
    private final DataSampleService samples;

    /**
     * 仅消费前一百条真实输入，不生成任务、对象分片或新数据版本。
     *
     * @param projectId 项目。
     * @param versionId 固定输入版本。
     * @param snapshot 已校验的当前图及部署绑定。
     * @param values 控制面授权的至多一百条真实样本。
     * @return 有界结果与真实节点计数。
     */
    public PipelineDryRunVO preview(
            String projectId,
            String versionId,
            PipelineSnapshot snapshot,
            List<DatasetSampleVO> values) {
        var input =
                values.stream()
                        .limit(100)
                        .map(
                                value ->
                                        samples.create(
                                                new DataSample(
                                                        value.getId(),
                                                        value.getModality(),
                                                        value.getSplit(),
                                                        List.of(versionId),
                                                        value.getTags(),
                                                        value.getPayload(),
                                                        null)))
                        .toList();
        var outputs = new HashMap<String, List<DataSample>>();
        var metrics = new ArrayList<PipelineNodeMetricsVO>();
        var runId = "preview-" + UUID.randomUUID();
        for (var node : dag.order(snapshot.getDefinition())) {
            var parents =
                    snapshot.getDefinition().getEdges().stream()
                            .filter(edge -> edge.getTarget().equals(node.getId()))
                            .map(edge -> edge.getSource())
                            .sorted()
                            .toList();
            var source =
                    unique(
                            parents.isEmpty()
                                    ? input
                                    : parents.stream()
                                            .flatMap(parent -> outputs.get(parent).stream())
                                            .limit(100)
                                            .toList());
            var start = System.nanoTime();
            var batch =
                    operators.apply(
                            projectId,
                            runId,
                            versionId,
                            node,
                            snapshot.getPlugins().get(node.getId()),
                            source);
            var result = unique(batch.getSamples().stream().limit(100).toList());
            outputs.put(node.getId(), result);
            metrics.add(
                    new PipelineNodeMetricsVO(
                            node.getId(),
                            source.size(),
                            result.size(),
                            batch.getFilteredCount(),
                            (System.nanoTime() - start) / 1_000_000,
                            "SUCCEEDED"));
        }
        var upstream =
                snapshot.getDefinition().getEdges().stream()
                        .map(edge -> edge.getSource())
                        .collect(Collectors.toSet());
        var result =
                snapshot.getDefinition().getNodes().stream()
                        .filter(node -> !upstream.contains(node.getId()))
                        .sorted(Comparator.comparing(PipelineNode::getId))
                        .flatMap(node -> outputs.get(node.getId()).stream())
                        .limit(100)
                        .map(
                                value ->
                                        new DatasetSampleVO(
                                                value.getSampleId(),
                                                value.getModality(),
                                                value.getSplit(),
                                                value.getPayload(),
                                                value.getTags()))
                        .toList();

        return new PipelineDryRunVO(result, List.copyOf(metrics));
    }

    /**
     * 有界预览也保持相同身份的汇合规则，不隐藏冲突样本。
     *
     * @param input 至多一百条当前边界输入。
     * @return 同内容去重后的有界真实输入。
     */
    private List<DataSample> unique(List<DataSample> input) {
        var values = new LinkedHashMap<String, DataSample>();
        for (var sample : input) {
            var prior = values.putIfAbsent(sample.getSampleId(), sample);

            if (prior != null && !prior.equals(sample)) {
                throw new HubException(ErrorCode.CONFLICT, "同一身份的汇合样本内容不一致");
            }
        }

        return List.copyOf(values.values());
    }
}
