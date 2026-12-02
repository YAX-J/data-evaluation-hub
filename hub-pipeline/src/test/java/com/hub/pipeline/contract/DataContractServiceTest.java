package com.hub.pipeline.contract;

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

import static org.junit.jupiter.api.Assertions.*;

class DataContractServiceTest {
    private final DataContractService service = new DataContractService();

    @Test
    void extractsNestedArrayAndEscapedFieldsAndRoundTripsContract() throws Exception {
        var contract = new DataContract("qa", "1", List.of(
                new FieldMapping("/messages/0/content", "prompt", true),
                new FieldMapping("/a~1b/~0answer", "reference", true),
                new FieldMapping("/documents", "context", false),
                new FieldMapping("/label", "label", false)));
        var payload = Map.<String, Object>of(
                "messages", List.of(Map.of("content", "question")),
                "a/b", Map.of("~answer", "answer"), "documents", List.of("source"), "label", 1);

        assertEquals(Map.of("prompt", "question", "reference", "answer", "context", List.of("source"),
                "label", BigDecimal.ONE), service.extract(contract, payload));
        var mapper = new ObjectMapper();
        assertEquals(contract, mapper.readValue(mapper.writeValueAsString(contract), DataContract.class));
    }

    @Test
    void handlesRootAndEmptyKeyPointers() {
        var root = new DataContract("root", "1", List.of(new FieldMapping("", "context", true)));
        var emptyKey = new DataContract("empty", "1", List.of(new FieldMapping("/", "prompt", true)));
        assertEquals(Map.of("context", Map.of("", "value")), service.extract(root, Map.of("", "value")));
        assertEquals(Map.of("prompt", "value"), service.extract(emptyKey, Map.of("", "value")));
    }

    @Test
    void omitsOptionalMissingOrNullValuesButPreservesFalseAndEmptyValues() {
        var contract = new DataContract("qa", "1", List.of(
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

    @ParameterizedTest
    @ValueSource(strings = {"/absent", "/missing/nested", "/messages/1", "/messages/-", "/messages/01",
            "/messages/99999999999999999999999999999", "/messages/0/nope", "/null"})
    void requiredMissingNullOrInvalidArrayAccessHasDomainError(String pointer) {
        var contract = new DataContract("qa", "1", List.of(new FieldMapping(pointer, "prompt", true)));
        var payload = new HashMap<String, Object>();
        payload.put("messages", List.of("scalar"));
        payload.put("null", null);
        assertEquals(ErrorCode.REQUIRED_FIELD_MISSING,
                assertThrows(HubException.class, () -> service.extract(contract, payload)).getErrorCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"prompt", "$.prompt", "/bad~", "/bad~2", "/line\n~2"})
    void rejectsInvalidJsonPointers(String pointer) {
        assertEquals(ErrorCode.INVALID_FIELD_MAPPING,
                assertThrows(HubException.class, () -> new FieldMapping(pointer, "prompt", true)).getErrorCode());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"answer", "PROMPT", " "})
    void rejectsUnknownCanonicalTarget(String target) {
        assertEquals(ErrorCode.INVALID_FIELD_MAPPING,
                assertThrows(HubException.class, () -> new FieldMapping("/x", target, true)).getErrorCode());
    }

    @Test
    void rejectsIncompleteContractsNullMappingsAndDuplicateTargets() {
        var mapping = new FieldMapping("/x", "prompt", true);
        List<Runnable> invalid = List.of(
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
        assertEquals(ErrorCode.INVALID_FIELD_MAPPING,
                assertThrows(HubException.class, () -> service.extract(duplicate, Map.of("x", "value"))).getErrorCode());
        var contract = new DataContract("qa", "1", List.of(mapping));
        assertThrows(HubException.class, () -> service.extract(contract, null));
    }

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
        assertThrows(UnsupportedOperationException.class, () -> contract.getFieldMappings().clear());
        assertThrows(UnsupportedOperationException.class, extracted::clear);
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>) extracted.get("context")).clear());
    }
}
