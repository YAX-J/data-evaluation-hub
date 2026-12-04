package com.hub.pipeline.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.contract.DataContract;
import com.hub.core.contract.FieldMapping;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** 字段映射服务测试，覆盖嵌套路径、数组、转义、必填和不可变结果。 */
class DataContractServiceTest {

    /** 待测或由测试容器注入的字段映射服务。 */
    private final DataContractService service = new DataContractService();

    /**
     * 验证嵌套对象、数组和转义字段的提取结果，以及契约自身的 JSON 恢复。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void extractsNestedArrayAndEscapedFieldsAndRoundTripsContract() throws Exception {
        var contract =
                new DataContract(
                        "qa",
                        "1",
                        List.of(
                                new FieldMapping("/messages/0/content", "prompt", true),
                                new FieldMapping("/a~1b/~0answer", "reference", true),
                                new FieldMapping("/documents", "context", false),
                                new FieldMapping("/label", "label", false)));
        var payload =
                Map.<String, Object>of(
                        "messages",
                        List.of(Map.of("content", "question")),
                        "a/b",
                        Map.of("~answer", "answer"),
                        "documents",
                        List.of("source"),
                        "label",
                        1);
        assertEquals(
                Map.of(
                        "prompt",
                        "question",
                        "reference",
                        "answer",
                        "context",
                        List.of("source"),
                        "label",
                        BigDecimal.ONE),
                service.extract(contract, payload));
        var mapper = new ObjectMapper();
        assertEquals(
                contract,
                mapper.readValue(mapper.writeValueAsString(contract), DataContract.class));
    }

    /** 验证空指针读取整个载荷，单斜杠指针读取空字符串键。 */
    @Test
    void handlesRootAndEmptyKeyPointers() {
        var root = new DataContract("root", "1", List.of(new FieldMapping("", "context", true)));
        var emptyKey =
                new DataContract("empty", "1", List.of(new FieldMapping("/", "prompt", true)));
        assertEquals(
                Map.of("context", Map.of("", "value")), service.extract(root, Map.of("", "value")));
        assertEquals(Map.of("prompt", "value"), service.extract(emptyKey, Map.of("", "value")));
    }

    /** 验证缺失或空引用的可选字段被省略，同时保留 false 和空字符串。 */
    @Test
    void omitsOptionalMissingOrNullValuesButPreservesFalseAndEmptyValues() {
        var contract =
                new DataContract(
                        "qa",
                        "1",
                        List.of(
                                new FieldMapping("/absent", "reference", false),
                                new FieldMapping("/null", "context", false),
                                new FieldMapping("/false", "label", true),
                                new FieldMapping("/empty", "prompt", true)));
        var payload = new HashMap<String, Object>();
        payload.put("null", null);
        payload.put("false", false);
        payload.put("empty", "");
        assertEquals(Map.of("label", false, "prompt", ""), service.extract(contract, payload));
    }

    /**
     * 验证必填路径缺失、值为空或数组访问无效时返回统一领域错误。
     *
     * @param pointer 需要验证的来源字段路径。
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "/absent",
                "/missing/nested",
                "/messages/1",
                "/messages/-",
                "/messages/01",
                "/messages/99999999999999999999999999999",
                "/messages/0/nope",
                "/null"
            })
    void requiredMissingNullOrInvalidArrayAccessHasDomainError(String pointer) {
        var contract =
                new DataContract("qa", "1", List.of(new FieldMapping(pointer, "prompt", true)));
        var payload = new HashMap<String, Object>();
        payload.put("messages", List.of("scalar"));
        payload.put("null", null);
        assertEquals(
                ErrorCode.REQUIRED_FIELD_MISSING,
                assertThrows(HubException.class, () -> service.extract(contract, payload))
                        .getErrorCode());
    }

    /**
     * 验证字段映射拒绝错误路径前缀及非法转义。
     *
     * @param pointer 需要验证的来源字段路径。
     */
    @ParameterizedTest
    @ValueSource(strings = {"prompt", "$.prompt", "/bad~", "/bad~2", "/line\n~2"})
    void rejectsInvalidJsonPointers(String pointer) {
        assertEquals(
                ErrorCode.INVALID_FIELD_MAPPING,
                assertThrows(HubException.class, () -> new FieldMapping(pointer, "prompt", true))
                        .getErrorCode());
    }

    /**
     * 验证字段映射拒绝未定义或空白的标准目标字段。
     *
     * @param target 需要验证的标准目标字段。
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"answer", "PROMPT", " "})
    void rejectsUnknownCanonicalTarget(String target) {
        assertEquals(
                ErrorCode.INVALID_FIELD_MAPPING,
                assertThrows(HubException.class, () -> new FieldMapping("/x", target, true))
                        .getErrorCode());
    }

    /** 验证拒绝不完整契约、空规则和重复目标，并明确处理空载荷。 */
    @Test
    void rejectsIncompleteContractsNullMappingsAndDuplicateTargets() {
        var mapping = new FieldMapping("/x", "prompt", true);
        List<Runnable> invalid =
                List.of(
                        () -> new FieldMapping(null, "prompt", false),
                        () -> new DataContract(null, "1", List.of(mapping)),
                        () -> new DataContract("qa", " ", List.of(mapping)),
                        () -> new DataContract("qa", "1", null),
                        () -> new DataContract("qa", "1", List.of()),
                        () -> new DataContract("qa", "1", Arrays.asList((FieldMapping) null)));
        for (Runnable construct : invalid) {
            assertThrows(HubException.class, construct::run);
        }
        var duplicate = new DataContract("qa", "1", List.of(mapping, mapping));
        assertEquals(
                ErrorCode.INVALID_FIELD_MAPPING,
                assertThrows(
                                HubException.class,
                                () -> service.extract(duplicate, Map.of("x", "value")))
                        .getErrorCode());
        var contract = new DataContract("qa", "1", List.of(mapping));
        assertThrows(HubException.class, () -> service.extract(contract, null));
    }

    /** 验证契约规则与提取结果均为独立的不可修改快照。 */
    @Test
    void snapshotsMappingDefinitionsAndExtractedCollections() {
        var mappings = new ArrayList<>(List.of(new FieldMapping("/docs", "context", true)));
        var docs = new ArrayList<>(List.of("original"));
        var contract = new DataContract("qa", "1", mappings);
        Map<String, Object> extracted = service.extract(contract, Map.of("docs", docs));
        mappings.clear();
        docs.clear();
        assertEquals(1, contract.getFieldMappings().size());
        assertEquals(List.of("original"), extracted.get("context"));
        assertThrows(
                UnsupportedOperationException.class, () -> contract.getFieldMappings().clear());
        assertThrows(UnsupportedOperationException.class, extracted::clear);
        assertThrows(
                UnsupportedOperationException.class,
                () -> ((List<?>) extracted.get("context")).clear());
    }
}
