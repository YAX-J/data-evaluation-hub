package com.hub.pipeline.contract;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** 样本服务测试，覆盖指纹协议、数值规范化、内容变化、异常输入及深层不可变性。 */
class DataSampleServiceTest {

    /** 待测的样本规范化与指纹服务。 */
    private final DataSampleService service = new DataSampleService();

    /** 用于验证 JSON 序列化与恢复行为的对象映射器。 */
    private final ObjectMapper mapper =
            new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    /**
     * 验证各模态样本经 JSON 恢复后可通过业务验证，并保持规范化内容及指纹。
     *
     * @param modality 样本的数据模态。
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @ParameterizedTest
    @EnumSource(Modality.class)
    void jacksonRoundTripPreservesContentAndFingerprint(Modality modality) throws Exception {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("prompt", "中文\n\"quoted\" \\ emoji 😀");
        payload.put(
                "context",
                List.of(Map.of("score", new BigDecimal("0.12345678901234567890123456789"))));
        payload.put("missing", null);
        payload.put("large", new BigInteger("123456789012345678901234567890"));
        payload.put("values", Arrays.asList(true, false, null, 0, -1));
        var original =
                create(
                        "s1",
                        modality,
                        DataSplit.GOLD,
                        List.of("source-a"),
                        List.of("rag"),
                        payload);
        String json = mapper.writeValueAsString(original);
        var restored = mapper.readValue(json, DataSample.class);
        assertDoesNotThrow(() -> service.verify(restored));
        assertEquals(original, service.create(restored));
        assertEquals(original.getContentHash(), restored.getContentHash());
        assertEquals(7, mapper.readTree(json).size());
    }

    /**
     * 验证内容指纹遵循固定的 v1 编码和 SHA-256 协议。
     *
     * @throws Exception Java 平台无法提供 SHA-256 算法时抛出。
     */
    @Test
    void fingerprintHasAStableKnownEncoding() throws Exception {
        String canonical = "hub-sample-v1\nTEXT\n{\"prompt\":\"hello\"}";
        String expected =
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected, sample(Map.of("prompt", "hello")).getContentHash());
    }

    /** 验证嵌套字段顺序及等值数值的表示差异不会改变指纹。 */
    @Test
    void nestedKeyOrderAndEquivalentNumbersDoNotChangeFingerprint() {
        var first = new LinkedHashMap<String, Object>();
        first.put("z", List.of(Map.of("b", 2, "a", 1)));
        first.put("a", 1000);
        var nested = new LinkedHashMap<String, Object>();
        nested.put("a", new BigDecimal("1.00"));
        nested.put("b", 2.0);
        var second = new LinkedHashMap<String, Object>();
        second.put("a", new BigDecimal("1E+3"));
        second.put("z", List.of(nested));
        assertEquals(sample(first).getContentHash(), sample(second).getContentHash());
        assertEquals(
                sample(Map.of("x", -0.0)).getContentHash(),
                sample(Map.of("x", 0)).getContentHash());
    }

    /** 验证身份、分区、来源和标签变化不影响相同内容的指纹。 */
    @Test
    void sameContentAcrossSplitsAndSourcesHasSameFingerprint() {
        var train =
                create(
                        "train",
                        Modality.TEXT,
                        DataSplit.TRAIN,
                        List.of("a"),
                        List.of("old"),
                        Map.of("x", 1));
        var eval =
                create(
                        "eval",
                        Modality.TEXT,
                        DataSplit.EVAL,
                        List.of("b"),
                        List.of("new"),
                        Map.of("x", 1));
        assertEquals(train.getContentHash(), eval.getContentHash());
    }

    /** 验证内容、模态或数组顺序变化会改变指纹。 */
    @Test
    void contentModalityAndArrayOrderAffectFingerprint() {
        String hash = sample(Map.of("x", List.of(1, 2))).getContentHash();
        assertNotEquals(hash, sample(Map.of("x", List.of(2, 1))).getContentHash());
        assertNotEquals(hash, sample(Map.of("x", List.of(1, 3))).getContentHash());
        assertNotEquals(
                hash,
                create(
                                "s",
                                Modality.IMAGE,
                                DataSplit.EVAL,
                                List.of(),
                                List.of(),
                                Map.of("x", List.of(1, 2)))
                        .getContentHash());
    }

    /** 验证换行与转义文本、缺失与空值及不同异常 UTF-16 单元获得不同指纹。 */
    @Test
    void distinguishesEscapesNullsAndMalformedUnicode() {
        assertNotEquals(
                sample(Map.of("x", "\n")).getContentHash(),
                sample(Map.of("x", "\\n")).getContentHash());
        assertNotEquals(
                sample(Map.of("x", "\uD800")).getContentHash(),
                sample(Map.of("x", "?")).getContentHash());
        assertNotEquals(
                sample(Map.of("x", "\uD800")).getContentHash(),
                sample(Map.of("x", "\uD801")).getContentHash());
        assertNotEquals(
                sample(Map.of()).getContentHash(),
                sample(Collections.singletonMap("x", null)).getContentHash());
    }

    /** 验证样本服务输出不保留原始载荷、标签和来源的可变引用。 */
    @Test
    void freezesAllCollectionsAndDoesNotRetainCallerReferences() {
        var nested = new HashMap<String, Object>();
        nested.put("prompt", "before");
        var items = new ArrayList<Object>(List.of(nested));
        var payload = new HashMap<String, Object>(Map.of("items", items));
        var tags = new ArrayList<>(List.of("tag"));
        var origins = new ArrayList<>(List.of("origin"));
        var sample = create("s", Modality.TEXT, DataSplit.EVAL, origins, tags, payload);
        String before = sample.getContentHash();
        nested.put("prompt", "after");
        items.clear();
        payload.clear();
        tags.clear();
        origins.clear();
        List<?> frozenItems = (List<?>) sample.getPayload().get("items");
        assertEquals("before", ((Map<?, ?>) frozenItems.getFirst()).get("prompt"));
        assertEquals(List.of("tag"), sample.getTags());
        assertEquals(List.of("origin"), sample.getSourceLineage());
        assertEquals(before, sample.getContentHash());
        assertThrows(UnsupportedOperationException.class, () -> sample.getPayload().clear());
        assertThrows(UnsupportedOperationException.class, frozenItems::clear);
        assertThrows(
                UnsupportedOperationException.class,
                () -> ((Map<?, ?>) frozenItems.getFirst()).clear());
        assertThrows(UnsupportedOperationException.class, () -> sample.getTags().clear());
        assertThrows(UnsupportedOperationException.class, () -> sample.getSourceLineage().clear());
    }

    /**
     * 验证构造服务和 JSON 恢复后的显式验证均拒绝被篡改内容或伪造指纹。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void rejectsForgedFingerprintIncludingWhenDeserializing() throws Exception {
        var original = sample(Map.of("prompt", "hello"));
        assertEquals(
                original,
                create(
                        original.getSampleId(),
                        original.getModality(),
                        original.getSplit(),
                        original.getSourceLineage(),
                        original.getTags(),
                        original.getPayload(),
                        original.getContentHash()));
        var exception =
                assertThrows(
                        HubException.class,
                        () ->
                                create(
                                        "s",
                                        Modality.TEXT,
                                        DataSplit.EVAL,
                                        List.of(),
                                        List.of(),
                                        Map.of(),
                                        "0".repeat(64)));
        assertEquals(ErrorCode.CONTENT_HASH_MISMATCH, exception.getErrorCode());
        String json = mapper.writeValueAsString(original).replace("hello", "changed");
        var restored = mapper.readValue(json, DataSample.class);
        assertEquals(
                ErrorCode.CONTENT_HASH_MISMATCH,
                assertThrows(HubException.class, () -> service.verify(restored)).getErrorCode());
        assertEquals(
                ErrorCode.CONTENT_HASH_MISMATCH,
                assertThrows(HubException.class, () -> service.create(restored)).getErrorCode());
    }

    /**
     * 验证允许空载荷，并由业务服务为缺失指纹的输入重新计算指纹。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void permitsEmptyPayloadAndRecomputesMissingFingerprint() throws Exception {
        var original = sample(Map.of());
        var tree = (ObjectNode) mapper.valueToTree(original);
        tree.remove("contentHash");
        assertEquals(original, service.create(mapper.treeToValue(tree, DataSample.class)));
    }

    /** 验证缺失样本身份、模态、分区、来源、标签或载荷时拒绝构造。 */
    @Test
    void rejectsMissingRequiredSampleMetadata() {
        List<Runnable> invalid =
                List.of(
                        () ->
                                create(
                                        null,
                                        Modality.TEXT,
                                        DataSplit.EVAL,
                                        List.of(),
                                        List.of(),
                                        Map.of()),
                        () ->
                                create(
                                        " ",
                                        Modality.TEXT,
                                        DataSplit.EVAL,
                                        List.of(),
                                        List.of(),
                                        Map.of()),
                        () -> create("s", null, DataSplit.EVAL, List.of(), List.of(), Map.of()),
                        () -> create("s", Modality.TEXT, null, List.of(), List.of(), Map.of()),
                        () -> create("s", Modality.TEXT, DataSplit.EVAL, null, List.of(), Map.of()),
                        () -> create("s", Modality.TEXT, DataSplit.EVAL, List.of(), null, Map.of()),
                        () ->
                                create(
                                        "s",
                                        Modality.TEXT,
                                        DataSplit.EVAL,
                                        List.of(),
                                        List.of(),
                                        null),
                        () ->
                                create(
                                        "s",
                                        Modality.TEXT,
                                        DataSplit.EVAL,
                                        List.of(),
                                        Arrays.asList((String) null),
                                        Map.of()),
                        () ->
                                create(
                                        "s",
                                        Modality.TEXT,
                                        DataSplit.EVAL,
                                        List.of(" "),
                                        List.of(),
                                        Map.of()));
        for (Runnable construct : invalid) {
            assertEquals(
                    ErrorCode.INVALID_ARGUMENT,
                    assertThrows(HubException.class, construct::run).getErrorCode());
        }
    }

    /**
     * 验证非 JSON 对象、非有限数值和非法键类型被拒绝。
     *
     * @param value 本次参数化测试使用的边界值或非法值。
     */
    @ParameterizedTest
    @MethodSource("invalidValues")
    void rejectsNonJsonValues(Object value) {
        var exception = assertThrows(HubException.class, () -> sample(Map.of("value", value)));
        assertEquals(ErrorCode.INVALID_PAYLOAD, exception.getErrorCode());
    }

    /**
     * 提供非 JSON 值、非有限数值和非法键类型。
     *
     * @return 用于异常分支校验的参数流。
     */
    static Stream<Arguments> invalidValues() {
        return Stream.of(
                        Double.NaN,
                        Double.POSITIVE_INFINITY,
                        Float.NEGATIVE_INFINITY,
                        new Object(),
                        new int[] {1},
                        Set.of("x"),
                        Map.of(1, "not a string key"))
                .map(Arguments::of);
    }

    /** 验证拒绝循环引用和过深嵌套，同时允许多处引用同一无环子对象。 */
    @Test
    void rejectsCyclesAndExcessiveDepthButAllowsSharedSubtrees() {
        var cycle = new HashMap<String, Object>();
        cycle.put("self", cycle);
        assertEquals(
                ErrorCode.INVALID_PAYLOAD,
                assertThrows(HubException.class, () -> sample(cycle)).getErrorCode());
        var cycleList = new ArrayList<Object>();
        cycleList.add(cycleList);
        assertThrows(HubException.class, () -> sample(Map.of("x", cycleList)));
        Map<String, Object> deep = Map.of();
        for (int index = 0; index < 130; index++) {
            deep = Map.of("nested", deep);
        }
        Map<String, Object> excessive = deep;
        assertThrows(HubException.class, () -> sample(excessive));
        var shared = Map.of("value", 1);
        assertDoesNotThrow(() -> sample(Map.of("a", shared, "b", shared)));
    }

    /**
     * 通过业务样本服务构建并规范化测试输入，同时校验可选的已有指纹。
     *
     * @param id 测试对象的标识。
     * @param modality 样本的数据模态。
     * @param split 样本用途分区，实际隔离检查由业务运行器负责。
     * @param sources 测试样本的来源引用列表。
     * @param tags 描述样本用途或特征的标签列表。
     * @param payload 待复制、规范化或提取的 JSON 载荷。
     * @return 带有正确内容指纹的不可变测试样本。
     */
    private DataSample create(
            String id,
            Modality modality,
            DataSplit split,
            List<String> sources,
            List<String> tags,
            Map<String, Object> payload) {
        return create(id, modality, split, sources, tags, payload, null);
    }

    /**
     * 通过业务样本服务构建并规范化测试输入，同时校验可选的已有指纹。
     *
     * @param id 测试对象的标识。
     * @param modality 样本的数据模态。
     * @param split 样本用途分区，实际隔离检查由业务运行器负责。
     * @param sources 测试样本的来源引用列表。
     * @param tags 描述样本用途或特征的标签列表。
     * @param payload 待复制、规范化或提取的 JSON 载荷。
     * @param hash 用于测试的内容指纹。
     * @return 带有正确内容指纹的不可变测试样本。
     */
    private DataSample create(
            String id,
            Modality modality,
            DataSplit split,
            List<String> sources,
            List<String> tags,
            Map<String, Object> payload,
            String hash) {
        return service.create(new DataSample(id, modality, split, sources, tags, payload, hash));
    }

    /**
     * 创建使用默认身份和评测分区的样本，并通过服务规范化及生成指纹。
     *
     * @param payload 待复制、规范化或提取的 JSON 载荷。
     * @return 当前场景使用的测试样本。
     */
    private DataSample sample(Map<String, Object> payload) {
        return create("s1", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), payload);
    }
}
