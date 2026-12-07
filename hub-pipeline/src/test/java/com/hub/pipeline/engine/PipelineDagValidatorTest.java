package com.hub.pipeline.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.dto.pipeline.PipelineEdge;
import com.hub.core.dto.pipeline.PipelineNode;
import com.hub.core.dto.pipeline.PipelinePosition;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.exception.HubException;
import com.hub.pipeline.service.pipeline.PipelineDagValidator;
import com.hub.pipeline.service.pipeline.PipelineJson;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 服务端 DAG 回归，拒绝越过前端直接提交的非法图。 */
class PipelineDagValidatorTest {

    /** 与真实业务相同的服务端图校验器。 */
    private final PipelineDagValidator validator =
            new PipelineDagValidator(new PipelineJson(new ObjectMapper()));

    /** 验证单节点与菱形分支均产生稳定且满足依赖的拓扑顺序。 */
    @Test
    void sortsRealDependenciesDeterministically() {
        assertEquals(
                List.of("a"),
                validator.order(graph(List.of(node("a")), List.of())).stream()
                        .map(PipelineNode::getId)
                        .toList());
        var edges = List.of(edge("a", "b"), edge("a", "c"), edge("b", "d"), edge("c", "d"));
        assertEquals(
                List.of("a", "b", "c", "d"),
                validator
                        .order(graph(List.of(node("d"), node("c"), node("b"), node("a")), edges))
                        .stream()
                        .map(PipelineNode::getId)
                        .toList());
    }

    /** 验证空图、重复节点、缺失端点、重复边及孤立节点都失败关闭。 */
    @Test
    void rejectsIncompleteAndAmbiguousGraphs() {
        var invalid =
                List.of(
                        graph(List.of(), List.of()),
                        graph(List.of(node("a"), node("a")), List.of()),
                        graph(List.of(node("a")), List.of(edge("a", "missing"))),
                        graph(
                                List.of(node("a"), node("b")),
                                List.of(edge("a", "b"), new PipelineEdge("another", "a", "b"))),
                        graph(List.of(node("a"), node("b")), List.of()),
                        graph(List.of(node("__output")), List.of()));
        for (var value : invalid) {
            assertThrows(HubException.class, () -> validator.order(value));
        }
        assertThrows(HubException.class, () -> validator.order(null));
    }

    /** 验证自环、有向环与不合法位置不能保存。 */
    @Test
    void rejectsCyclesAndNonFinitePositions() {
        assertThrows(
                HubException.class,
                () -> validator.order(graph(List.of(node("a")), List.of(edge("a", "a")))));
        assertThrows(
                HubException.class,
                () ->
                        validator.order(
                                graph(
                                        List.of(node("a"), node("b")),
                                        List.of(edge("a", "b"), edge("b", "a")))));
        var value = node("a");
        value.setPosition(new PipelinePosition(Double.NaN, 0));
        assertThrows(HubException.class, () -> validator.order(graph(List.of(value), List.of())));
    }

    /**
     * 构造无私有业务规则的图夹具。
     *
     * @param nodes 当前节点。
     * @param edges 当前连线。
     * @return 待验证图。
     */
    private PipelineWriteRequest graph(List<PipelineNode> nodes, List<PipelineEdge> edges) {
        return new PipelineWriteRequest("测试图", "", nodes, edges, null);
    }

    /**
     * 构造具有有效固定引用的节点。
     *
     * @param id 图内标识。
     * @return 测试节点。
     */
    private PipelineNode node(String id) {
        return new PipelineNode(id, "registered-op", id, new PipelinePosition(0, 0), Map.of());
    }

    /**
     * 构造固定有向边。
     *
     * @param source 上游。
     * @param target 下游。
     * @return 测试边。
     */
    private PipelineEdge edge(String source, String target) {
        return new PipelineEdge(source + "-" + target, source, target);
    }
}
