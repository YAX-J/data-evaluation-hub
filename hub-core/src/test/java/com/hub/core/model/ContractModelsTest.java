package com.hub.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.contract.DataContract;
import com.hub.core.contract.FieldMapping;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 核心模型测试，验证字段约束、JSON 恢复、深层不可变性及业务职责边界。 */
class ContractModelsTest {

    /** 用于验证 JSON 序列化与恢复行为的对象映射器。 */
    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * 验证样本草稿构造和 JSON 恢复只承载数据，不自动计算内容指纹。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void draftsRemainDataAndDoNotCalculateFingerprintsDuringConstructionOrJsonRestoration()
            throws Exception {
        var draft =
                new DataSample(
                        "s", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of("x", 1));
        assertNull(draft.getContentHash());
        assertInstanceOf(Integer.class, draft.getPayload().get("x"));
        assertEquals(draft, mapper.readValue(mapper.writeValueAsString(draft), DataSample.class));
        var declared =
                new DataSample(
                        "s",
                        Modality.TEXT,
                        DataSplit.EVAL,
                        List.of(),
                        List.of(),
                        Map.of("x", 1),
                        "a".repeat(64));
        assertEquals(
                declared, mapper.readValue(mapper.writeValueAsString(declared), DataSample.class));
    }

    /** 验证构造器和 Builder 对嵌套载荷及标签进行深层防御性复制。 */
    @Test
    void builderAndConstructorFreezeNestedPayloadAndMetadata() {
        var nested = new HashMap<String, Object>();
        nested.put("question", "original");
        nested.put("optional", null);
        var list = new ArrayList<>(List.of(nested));
        var tags = new ArrayList<>(List.of("tag"));
        var sample =
                DataSample.builder()
                        .sampleId("s")
                        .modality(Modality.TEXT)
                        .split(DataSplit.GOLD)
                        .sourceLineage(List.of())
                        .tags(tags)
                        .payload(Map.of("items", list))
                        .build();
        nested.put("question", "changed");
        list.clear();
        tags.clear();
        var frozen = (List<?>) sample.getPayload().get("items");
        var item = (Map<?, ?>) frozen.getFirst();
        assertEquals("original", item.get("question"));
        assertTrue(item.containsKey("optional"));
        assertEquals(List.of("tag"), sample.getTags());
        assertThrows(UnsupportedOperationException.class, item::clear);
        assertThrows(UnsupportedOperationException.class, frozen::clear);
        assertThrows(UnsupportedOperationException.class, () -> sample.getPayload().clear());
        assertThrows(UnsupportedOperationException.class, () -> sample.getTags().clear());
    }

    /**
     * 验证映射声明可往返序列化且复制规则列表，构造时不执行映射业务。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void mappingDeclarationsRoundTripAndCopyDefinitionsWithoutExecutingThem() throws Exception {
        var mapping = new FieldMapping("/question", "prompt", true);
        var mappings = new ArrayList<>(List.of(mapping, mapping));
        var contract = new DataContract("qa", "1", mappings);
        mappings.clear();
        assertEquals(2, contract.getFieldMappings().size());
        assertEquals(
                contract,
                mapper.readValue(mapper.writeValueAsString(contract), DataContract.class));
        assertThrows(
                UnsupportedOperationException.class, () -> contract.getFieldMappings().clear());
    }

    /**
     * 验证版本和血缘模型仅保存元数据，关系是否合法交由业务服务判断。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void versionModelsCarryMetadataWhileBusinessServicesDecideLineageValidity() throws Exception {
        var parents = new ArrayList<>(List.of("v2", "v2"));
        var version =
                new DatasetVersion(
                        "v2", "p", "d", "2", "a".repeat(64), URI.create("relative"), "{}", parents);
        var edge = new LineageEdge("p", "v2", "v2", "normalize@1", "run");
        parents.clear();
        assertEquals(List.of("v2", "v2"), version.getParentVersionIds());
        assertEquals(
                version,
                mapper.readValue(mapper.writeValueAsString(version), DatasetVersion.class));
        assertEquals(edge, mapper.readValue(mapper.writeValueAsString(edge), LineageEdge.class));
        assertThrows(
                UnsupportedOperationException.class, () -> version.getParentVersionIds().clear());
    }

    /** 验证模型脱离 Spring 容器后仍通过构造入口执行基本字段约束。 */
    @Test
    void fieldConstraintsRemainEnforcedWithoutSpring() {
        assertThrows(HubException.class, () -> DataSample.builder().build());
        assertThrows(
                HubException.class,
                () ->
                        new DataSample(
                                "s",
                                Modality.TEXT,
                                DataSplit.EVAL,
                                List.of(),
                                List.of(),
                                Map.of(),
                                "not-a-hash"));
        assertThrows(HubException.class, () -> new FieldMapping("/bad~2", "prompt", true));
        assertThrows(HubException.class, () -> new DataContract("qa", "1", List.of()));
    }
}
