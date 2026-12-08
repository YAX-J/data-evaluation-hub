package com.hub.pipeline.engine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.hub.core.bo.pipeline.PipelineSnapshot;
import com.hub.core.dto.pipeline.PipelineEdge;
import com.hub.core.dto.pipeline.PipelineNode;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.vo.registry.PluginVO;
import com.hub.pipeline.contract.DataSampleService;
import com.hub.pipeline.operator.privacy.PrivacyRedactionOperator;
import com.hub.pipeline.service.registry.RuntimePluginCatalog;
import java.util.Map;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 验证实际产出边界只认可由内置脱敏算子收尾的所有分支。 */
class PipelineOutputTopologyTest {

    /** 后继改写或旁路都会使证明失效，重新脱敏覆盖每个终点后恢复。 */
    @Test
    void requiresRedactionAtEveryOutput() {
        var runtime = mock(RuntimePluginCatalog.class);
        var builtin = new PrivacyRedactionOperator();
        when(runtime.resolve(builtin.id(), "1.0.0")).thenReturn(builtin);
        var runner = new PipelineOperatorRunner(runtime, mock(DataSampleService.class));
        var privacy = PluginVO.builder().pluginId(builtin.id()).version("1.0.0").build();
        var rewrite = PluginVO.builder().pluginId("hub.normalize.text").version("1.0.0").build();
        var a = PipelineNode.builder().id("a").config(Map.of()).build();
        var b = PipelineNode.builder().id("b").config(Map.of()).build();
        var c = PipelineNode.builder().id("c").config(Map.of()).build();
        var graph = PipelineWriteRequest.builder().nodes(List.of(a, b, c))
                .edges(List.of(new PipelineEdge("ab", "a", "b"), new PipelineEdge("bc", "b", "c"))).build();
        var modified = new PipelineSnapshot(graph, Map.of("a", rewrite, "b", privacy, "c", rewrite));
        assertFalse(runner.providesPrivacyCoverage(modified, PipelineOutputTopology.sinks(modified.getDefinition())));

        graph.setEdges(List.of(new PipelineEdge("ab", "a", "b"), new PipelineEdge("ac", "a", "c")));
        var bypass = new PipelineSnapshot(graph, Map.of("a", rewrite, "b", privacy, "c", rewrite));
        assertFalse(runner.providesPrivacyCoverage(bypass, PipelineOutputTopology.sinks(bypass.getDefinition())));

        var covered = new PipelineSnapshot(graph, Map.of("a", rewrite, "b", privacy, "c", privacy));
        assertTrue(runner.providesPrivacyCoverage(covered, PipelineOutputTopology.sinks(covered.getDefinition())));
    }
}
