package com.hub.pipeline.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.contract.DataContract;
import com.hub.core.contract.FieldMapping;
import com.hub.core.enums.DataSplit;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Modality;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.model.DatasetVersion;
import com.hub.core.model.LineageEdge;
import com.hub.core.spi.DataContractMapper;
import com.hub.core.spi.DataSampleFactory;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = HubPipelineSpringBootTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class HubPipelineSpringBootTest {
    private final DataContractMapper service;
    private final DataSampleFactory samples;
    private final ObjectMapper mapper;
    private final Validator validator;

    @Autowired
    HubPipelineSpringBootTest(DataContractMapper service, DataSampleFactory samples, ObjectMapper mapper, Validator validator) {
        this.service = service;
        this.samples = samples;
        this.mapper = mapper;
        this.validator = validator;
    }

    @Test
    void autoDiscoversServiceAndEnforcesMethodValidation() {
        assertTrue(AopUtils.isAopProxy(service));
        var contract = contract();
        assertEquals(Map.of("prompt", "question"), service.extract(contract, Map.of("question", "question")));
        assertThrows(ConstraintViolationException.class, () -> service.extract(null, Map.of()));
        assertThrows(ConstraintViolationException.class, () -> service.extract(contract, null));
        assertThrows(ConstraintViolationException.class, () -> samples.create(null));
        assertThrows(ConstraintViolationException.class, () -> samples.verify(null));
        assertThrows(HubException.class, () -> samples.verify(new DataSample("s", Modality.TEXT,
                DataSplit.EVAL, List.of(), List.of(), Map.of())));
        assertDoesNotThrow(() -> samples.verify(sample(Map.of("question", "question"))));
        assertEquals(ErrorCode.REQUIRED_FIELD_MISSING,
                assertThrows(HubException.class, () -> service.extract(contract, Map.of())).getErrorCode());
    }

    @Test
    void bootObjectMapperPreservesDecimalPrecisionAndFingerprint() throws Exception {
        var original = sample(Map.of("score", new BigDecimal("0.12345678901234567890123456789")));
        var restored = mapper.readValue(mapper.writeValueAsString(original), DataSample.class);
        assertEquals(original, restored);
        assertEquals(original.getContentHash(), restored.getContentHash());
        assertEquals(original.getPayload().get("score"), restored.getPayload().get("score"));
        assertTrue(validator.validate(restored).isEmpty());
    }

    @Test
    void builderUsesValidatedConstructionAndDefensiveCopies() {
        var items = new ArrayList<>(List.of("original"));
        var built = sample(Map.of("items", items));
        items.clear();
        assertEquals(List.of("original"), built.getPayload().get("items"));
        assertEquals(ErrorCode.INVALID_ARGUMENT,
                assertThrows(HubException.class, () -> DataSample.builder().build()).getErrorCode());
        var mismatch = assertThrows(HubException.class, () -> samples.create(DataSample.builder()
                .sampleId("s").modality(Modality.TEXT).split(DataSplit.EVAL)
                .sourceLineage(List.of()).tags(List.of()).payload(Map.of())
                .contentHash("0".repeat(64)).build()));
        assertEquals(ErrorCode.CONTENT_HASH_MISMATCH, mismatch.getErrorCode());
    }

    @Test
    void annotatedBeansKeepStableJsonPropertyNames() throws Exception {
        var mapping = FieldMapping.builder().sourcePath("/question").targetField("prompt").required(true).build();
        var json = mapper.readTree(mapper.writeValueAsString(mapping));
        assertEquals(3, json.size());
        assertEquals("/question", json.get("sourcePath").asText());
        assertEquals("prompt", json.get("targetField").asText());
        assertTrue(json.get("required").asBoolean());
        assertEquals(mapping, mapper.treeToValue(json, FieldMapping.class));
    }

    @Test
    void snapshotBuildersPreserveJsonRestoration() throws Exception {
        var snapshot = DatasetVersion.builder().versionId("v2").projectId("p").datasetId("d")
                .version("2").contentHash("a".repeat(64)).storageUri(URI.create("s3://hub/p/d/v2"))
                .schemaJson("{}").parentVersionIds(List.of("v1")).build();
        var edge = LineageEdge.builder().projectId("p").parentVersionId("v1").childVersionId("v2")
                .operation("normalize@1").runId("run-1").build();
        assertTrue(validator.validate(snapshot).isEmpty());
        assertTrue(validator.validate(edge).isEmpty());
        assertEquals(snapshot, mapper.readValue(mapper.writeValueAsString(snapshot), DatasetVersion.class));
        assertEquals(edge, mapper.readValue(mapper.writeValueAsString(edge), LineageEdge.class));
    }

    private DataContract contract() {
        return DataContract.builder().name("qa").version("1").fieldMappings(List.of(
                FieldMapping.builder().sourcePath("/question").targetField("prompt").required(true).build())).build();
    }

    private DataSample sample(Map<String, Object> payload) {
        return samples.create(DataSample.builder().sampleId("s").modality(Modality.TEXT).split(DataSplit.EVAL)
                .sourceLineage(List.of()).tags(List.of()).payload(payload).build());
    }

    // No scan or explicit core import: the pipeline AutoConfiguration.imports must register the services.
    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApplication {}
}
