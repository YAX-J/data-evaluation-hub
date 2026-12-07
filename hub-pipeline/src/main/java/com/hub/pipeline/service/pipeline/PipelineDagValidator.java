package com.hub.pipeline.service.pipeline;

import com.hub.core.dto.pipeline.PipelineNode;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 服务端强制图完整性校验及确定性拓扑排序，不依赖编辑器的前端判断。 */
@Service
@RequiredArgsConstructor
public class PipelineDagValidator {

    /** 定义体积和配置深度边界。 */
    private final PipelineJson json;

    /**
     * 拒绝空图、重复身份、缺失端点、重复边、孤立连通分量与有向环。
     *
     * @param definition 已接收或已冻结定义。
     * @return 稳定拓扑顺序。
     */
    public List<PipelineNode> order(PipelineWriteRequest definition) {
        if (definition == null
                || definition.getNodes() == null
                || definition.getNodes().isEmpty()
                || definition.getNodes().size() > 32
                || definition.getEdges() == null
                || definition.getEdges().size() > 128) {
            throw invalid();
        }
        json.encode(definition);
        var nodes = new HashMap<String, PipelineNode>();
        var degree = new HashMap<String, Integer>();
        var outgoing = new HashMap<String, List<String>>();
        var adjacent = new HashMap<String, List<String>>();
        for (var node : definition.getNodes()) {
            if (node == null
                    || node.getId() == null
                    || !node.getId().matches("[A-Za-z0-9_-]{1,128}")
                    || node.getId().startsWith("__")
                    || node.getPluginId() == null
                    || !node.getPluginId().matches("[A-Za-z0-9_-]{1,128}")
                    || node.getLabel() == null
                    || node.getLabel().isBlank()
                    || node.getLabel().length() > 100
                    || node.getConfig() == null
                    || node.getPosition() == null
                    || !Double.isFinite(node.getPosition().getX())
                    || !Double.isFinite(node.getPosition().getY())
                    || nodes.putIfAbsent(node.getId(), node) != null) {
                throw invalid();
            }
            degree.put(node.getId(), 0);
            outgoing.put(node.getId(), new ArrayList<>());
            adjacent.put(node.getId(), new ArrayList<>());
        }
        var identities = new HashSet<String>();
        var connections = new HashSet<String>();
        for (var edge : definition.getEdges()) {
            if (edge == null
                    || edge.getId() == null
                    || !edge.getId().matches("[A-Za-z0-9_-]{1,128}")
                    || !identities.add(edge.getId())
                    || !nodes.containsKey(edge.getSource())
                    || !nodes.containsKey(edge.getTarget())
                    || edge.getSource().equals(edge.getTarget())
                    || !connections.add(edge.getSource() + "/" + edge.getTarget())) {
                throw invalid();
            }
            outgoing.get(edge.getSource()).add(edge.getTarget());
            adjacent.get(edge.getSource()).add(edge.getTarget());
            adjacent.get(edge.getTarget()).add(edge.getSource());
            degree.compute(edge.getTarget(), (key, value) -> value + 1);
        }
        var pending = new ArrayDeque<String>();
        var reachable = new HashSet<String>();
        pending.add(definition.getNodes().getFirst().getId());
        while (!pending.isEmpty()) {
            var id = pending.remove();

            if (reachable.add(id)) {
                pending.addAll(adjacent.get(id));
            }
        }
        if (reachable.size() != nodes.size()) {
            throw invalid();
        }

        var ready = new PriorityQueue<String>();
        degree.forEach(
                (id, value) -> {
                    if (value == 0) {
                        ready.add(id);
                    }
                });
        var result = new ArrayList<PipelineNode>();
        while (!ready.isEmpty()) {
            var id = ready.remove();
            result.add(nodes.get(id));
            for (var target : outgoing.get(id)) {
                if (degree.compute(target, (key, value) -> value - 1) == 0) {
                    ready.add(target);
                }
            }
        }
        if (result.size() != nodes.size()) {
            throw invalid();
        }

        return List.copyOf(result);
    }

    /**
     * 生成不回显节点配置的统一错误。
     *
     * @return 图约束异常。
     */
    private HubException invalid() {
        return new HubException(ErrorCode.INVALID_PAYLOAD, "流水线必须为有界、完整连通且无重复节点或边的有向无环图");
    }
}
