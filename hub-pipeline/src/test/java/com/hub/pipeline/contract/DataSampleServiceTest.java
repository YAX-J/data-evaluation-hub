package com.hub.pipeline.contract;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.*;

class DataSampleServiceTest {
    private final DataSampleService service = new DataSampleService();
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    @ParameterizedTest
    @EnumSource(Modality.class)
    void jacksonRoundTripPreservesContentAndFingerprint(Modality modality) throws Exception {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("prompt", "中文\n\"quoted\" \\ emoji 😀");
        payload.put("context", List.of(Map.of("score", new BigDecimal("0.12345678901234567890123456789"))));
        payload.put("missing", null);
        payload.put("large", new BigInteger("123456789012345678901234567890"));
        payload.put("values", Arrays.asList(true, false, null, 0, -1));
        var original = create("s1", modality, DataSplit.GOLD, List.of("source-a"), List.of("rag"), payload);

        String json = mapper.writeValueAsString(original);
        var restored = mapper.readValue(json, DataSample.class);

        assertDoesNotThrow(() -> service.verify(restored));
        assertEquals(original, service.create(restored));
        assertEquals(original.getContentHash(), restored.getContentHash());
        assertEquals(7, mapper.readTree(json).size());
    }

    @Test
    void fingerprintHasAStableKnownEncoding() throws Exception {
        String canonical = "hub-sample-v1\nTEXT\n{\"prompt\":\"hello\"}";
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        assertEquals(expected, sample(Map.of("prompt", "hello")).getContentHash());
    }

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
        assertEquals(sample(Map.of("x", -0.0)).getContentHash(), sample(Map.of("x", 0)).getContentHash());
    }

    @Test
    void sameContentAcrossSplitsAndSourcesHasSameFingerprint() {
        var train = create("train", Modality.TEXT, DataSplit.TRAIN, List.of("a"), List.of("old"), Map.of("x", 1));
        var eval = create("eval", Modality.TEXT, DataSplit.EVAL, List.of("b"), List.of("new"), Map.of("x", 1));
        assertEquals(train.getContentHash(), eval.getContentHash());
    }

    @Test
    void contentModalityAndArrayOrderAffectFingerprint() {
        String hash = sample(Map.of("x", List.of(1, 2))).getContentHash();
        assertNotEquals(hash, sample(Map.of("x", List.of(2, 1))).getContentHash());
        assertNotEquals(hash, sample(Map.of("x", List.of(1, 3))).getContentHash());
        assertNotEquals(hash, create("s", Modality.IMAGE, DataSplit.EVAL,
                List.of(), List.of(), Map.of("x", List.of(1, 2))).getContentHash());
    }

    @Test
    void distinguishesEscapesNullsAndMalformedUnicode() {
        assertNotEquals(sample(Map.of("x", "\n")).getContentHash(), sample(Map.of("x", "\\n")).getContentHash());
        assertNotEquals(sample(Map.of("x", "\uD800")).getContentHash(), sample(Map.of("x", "?")).getContentHash());
        assertNotEquals(sample(Map.of("x", "\uD800")).getContentHash(), sample(Map.of("x", "\uD801")).getContentHash());
        assertNotEquals(sample(Map.of()).getContentHash(), sample(java.util.Collections.singletonMap("x", null)).getContentHash());
    }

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
        assertThrows(UnsupportedOperationException.class, () -> ((Map<?, ?>) frozenItems.getFirst()).clear());
        assertThrows(UnsupportedOperationException.class, () -> sample.getTags().clear());
        assertThrows(UnsupportedOperationException.class, () -> sample.getSourceLineage().clear());
    }

    @Test
    void rejectsForgedFingerprintIncludingWhenDeserializing() throws Exception {
        var original = sample(Map.of("prompt", "hello"));
        assertEquals(original, create(original.getSampleId(), original.getModality(), original.getSplit(),
                original.getSourceLineage(), original.getTags(), original.getPayload(), original.getContentHash()));
        var exception = assertThrows(HubException.class, () -> create("s", Modality.TEXT, DataSplit.EVAL,
                List.of(), List.of(), Map.of(), "0".repeat(64)));
        assertEquals(ErrorCode.CONTENT_HASH_MISMATCH, exception.getErrorCode());

        String json = mapper.writeValueAsString(original).replace("hello", "changed");
        var restored = mapper.readValue(json, DataSample.class);
        assertEquals(ErrorCode.CONTENT_HASH_MISMATCH,
                assertThrows(HubException.class, () -> service.verify(restored)).getErrorCode());
        assertEquals(ErrorCode.CONTENT_HASH_MISMATCH,
                assertThrows(HubException.class, () -> service.create(restored)).getErrorCode());
    }

    @Test
    void permitsEmptyPayloadAndRecomputesMissingFingerprint() throws Exception {
        var original = sample(Map.of());
        var tree = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.valueToTree(original);
        tree.remove("contentHash");
        assertEquals(original, service.create(mapper.treeToValue(tree, DataSample.class)));
    }

    @Test
    void rejectsMissingRequiredSampleMetadata() {
        List<Runnable> invalid = List.of(
                () -> create(null, Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of()),
                () -> create(" ", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), Map.of()),
                () -> create("s", null, DataSplit.EVAL, List.of(), List.of(), Map.of()),
                () -> create("s", Modality.TEXT, null, List.of(), List.of(), Map.of()),
                () -> create("s", Modality.TEXT, DataSplit.EVAL, null, List.of(), Map.of()),
                () -> create("s", Modality.TEXT, DataSplit.EVAL, List.of(), null, Map.of()),
                () -> create("s", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), null),
                () -> create("s", Modality.TEXT, DataSplit.EVAL, List.of(), Arrays.asList((String) null), Map.of()),
                () -> create("s", Modality.TEXT, DataSplit.EVAL, List.of(" "), List.of(), Map.of()));
        for (Runnable construct : invalid) {
            assertEquals(ErrorCode.INVALID_ARGUMENT, assertThrows(HubException.class, construct::run).getErrorCode());
        }
    }

    @ParameterizedTest
    @MethodSource("invalidValues")
    void rejectsNonJsonValues(Object value) {
        var exception = assertThrows(HubException.class, () -> sample(Map.of("value", value)));
        assertEquals(ErrorCode.INVALID_PAYLOAD, exception.getErrorCode());
    }

    static Stream<Arguments> invalidValues() {
        return Stream.of(Double.NaN, Double.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                new Object(), new int[]{1}, java.util.Set.of("x"), Map.of(1, "not a string key"))
                .map(Arguments::of);
    }

    @Test
    void rejectsCyclesAndExcessiveDepthButAllowsSharedSubtrees() {
        var cycle = new HashMap<String, Object>();
        cycle.put("self", cycle);
        assertEquals(ErrorCode.INVALID_PAYLOAD, assertThrows(HubException.class, () -> sample(cycle)).getErrorCode());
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

    private DataSample create(String id, Modality modality, DataSplit split, List<String> sources,
                              List<String> tags, Map<String, Object> payload) {
        return create(id, modality, split, sources, tags, payload, null);
    }

    private DataSample create(String id, Modality modality, DataSplit split, List<String> sources,
                              List<String> tags, Map<String, Object> payload, String hash) {
        return service.create(new DataSample(id, modality, split, sources, tags, payload, hash));
    }

    private DataSample sample(Map<String, Object> payload) {
        return create("s1", Modality.TEXT, DataSplit.EVAL, List.of(), List.of(), payload);
    }
}
