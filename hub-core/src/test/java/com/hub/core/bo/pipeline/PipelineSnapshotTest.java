package com.hub.core.bo.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.core.dto.pipeline.PipelineNode;
import com.hub.core.dto.pipeline.PipelinePosition;
import com.hub.core.dto.pipeline.PipelineWriteRequest;
import com.hub.core.exception.HubException;
import com.hub.core.support.JsonTestSupport;
import com.hub.core.vo.registry.PluginVO;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 验证加工运行快照不可变、部署绑定被防御性复制，且 JSON 往返保留冻结定义。 */
class PipelineSnapshotTest {

    /** 构造器冻结按节点标识登记的部署契约，保留节点顺序并拒绝后续修改。 */
    @Test
    void freezesDeploymentBindings() {
        var plugins = new LinkedHashMap<String, PluginVO>();
        plugins.put("node-b", plugin("node-b"));
        plugins.put("node-a", plugin("node-a"));
        var snapshot = new PipelineSnapshot(definition(), plugins);
        plugins.clear();

        assertEquals(definition(), snapshot.getDefinition());
        assertEquals(List.of("node-b", "node-a"), new ArrayList<>(snapshot.getPlugins().keySet()));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.getPlugins().clear());
        assertThrows(
                UnsupportedOperationException.class,
                () -> snapshot.getPlugins().put("node-a", plugin("node-a")));
    }

    /** Lombok 构建器与构造器产出等价的不可变快照。 */
    @Test
    void buildsSameSnapshotWithBuilder() {
        var built =
                PipelineSnapshot.builder()
                        .definition(definition())
                        .plugins(Map.of("node-a", plugin("node-a")))
                        .build();

        assertEquals(new PipelineSnapshot(definition(), Map.of("node-a", plugin("node-a"))), built);
    }

    /**
     * JSON 序列化与恢复保留冻结定义和部署契约，恢复后的集合入口同样不可修改。
     *
     * @throws Exception JSON 编解码失败时由测试框架报告。
     */
    @Test
    void roundTripsJsonSnapshot() throws Exception {
        var snapshot =
                new PipelineSnapshot(definition(), Map.of("node-a", plugin("node-a")));
        var mapper = JsonTestSupport.mapper();
        var restored = mapper.readValue(mapper.writeValueAsString(snapshot), PipelineSnapshot.class);

        assertEquals(snapshot, restored);
        assertThrows(UnsupportedOperationException.class, () -> restored.getPlugins().clear());
    }

    /** 最终类、私有最终字段且不存在 setter，避免 Lombok 暴露可写入口。 */
    @Test
    void exposesOnlyReadonlyState() {
        assertTrue(Modifier.isFinal(PipelineSnapshot.class.getModifiers()));
        assertTrue(
                Arrays.stream(PipelineSnapshot.class.getDeclaredFields())
                        .filter(field -> !Modifier.isStatic(field.getModifiers()))
                        .allMatch(
                                field ->
                                        Modifier.isPrivate(field.getModifiers())
                                                && Modifier.isFinal(field.getModifiers())));
        assertFalse(
                Arrays.stream(PipelineSnapshot.class.getMethods())
                        .anyMatch(method -> method.getName().startsWith("set")));
    }

    /** 必填字段为空引用由构造入口拒绝，空部署绑定作为合法边界保留。 */
    @Test
    void rejectsMissingFieldsAndAllowsEmptyBindings() {
        assertThrows(HubException.class, () -> PipelineSnapshot.builder().build());
        assertThrows(HubException.class, () -> new PipelineSnapshot(null, Map.of()));
        assertThrows(HubException.class, () -> new PipelineSnapshot(definition(), null));
        assertEquals(Map.of(), new PipelineSnapshot(definition(), Map.of()).getPlugins());
    }

    /**
     * 创建固定图定义夹具，覆盖节点、位置及原修订号。
     *
     * @return 冻结图定义。
     */
    private PipelineWriteRequest definition() {
        return new PipelineWriteRequest(
                "快照图",
                "",
                List.of(
                        new PipelineNode(
                                "node-a",
                                "test.identity",
                                "节点",
                                new PipelinePosition(0, 0),
                                Map.of("prompt", "文本"))),
                List.of(),
                3L);
    }

    /**
     * 创建按节点登记的部署契约夹具，字段来自真实插件声明形态。
     *
     * @param nodeId 节点标识。
     * @return 已登记部署契约。
     */
    private PluginVO plugin(String nodeId) {
        return PluginVO.builder()
                .id("registered")
                .pluginId("test.identity")
                .version("1")
                .name("算子-" + nodeId)
                .description("测试算子")
                .configSchema(Map.of("type", "object"))
                .build();
    }
}
