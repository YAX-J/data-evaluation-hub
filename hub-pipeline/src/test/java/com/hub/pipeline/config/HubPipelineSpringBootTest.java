package com.hub.pipeline.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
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

/** 流水线容器集成测试，验证服务注入、方法校验、JSON 精度及 Builder 入口。 */
@SpringBootTest(
        classes = HubPipelineSpringBootTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class HubPipelineSpringBootTest {

    /** 待测或由测试容器注入的字段映射服务。 */
    private final DataContractMapper service;

    /** 由测试容器注入的样本规范化与指纹校验接口。 */
    private final DataSampleFactory samples;

    /** 用于验证 JSON 序列化与恢复行为的对象映射器。 */
    private final ObjectMapper mapper;

    /** 由测试容器提供的字段约束校验器。 */
    private final Validator validator;

    /**
     * 接收测试容器注入的服务和基础设施依赖。
     *
     * @param service 由测试容器注入的字段映射服务接口。
     * @param samples 由测试容器注入的样本规范化与指纹校验接口。
     * @param mapper 由测试容器注入的 JSON 对象映射器。
     * @param validator 由测试容器注入的字段约束校验器。
     */
    @Autowired
    HubPipelineSpringBootTest(
            DataContractMapper service,
            DataSampleFactory samples,
            ObjectMapper mapper,
            Validator validator) {
        this.service = service;
        this.samples = samples;
        this.mapper = mapper;
        this.validator = validator;
    }

    /** 验证流水线服务可被自动注入，且方法校验和领域校验分别生效。 */
    @Test
    void autoDiscoversServiceAndEnforcesMethodValidation() {
        assertTrue(AopUtils.isAopProxy(service));
        var contract = contract();
        assertEquals(
                Map.of("prompt", "question"),
                service.extract(contract, Map.of("question", "question")));
        assertThrows(ConstraintViolationException.class, () -> service.extract(null, Map.of()));
        assertThrows(ConstraintViolationException.class, () -> service.extract(contract, null));
        assertThrows(ConstraintViolationException.class, () -> samples.create(null));
        assertThrows(ConstraintViolationException.class, () -> samples.verify(null));
        assertThrows(
                HubException.class,
                () ->
                        samples.verify(
                                new DataSample(
                                        "s",
                                        Modality.TEXT,
                                        DataSplit.EVAL,
                                        List.of(),
                                        List.of(),
                                        Map.of())));
        assertDoesNotThrow(() -> samples.verify(sample(Map.of("question", "question"))));
        assertEquals(
                ErrorCode.REQUIRED_FIELD_MISSING,
                assertThrows(HubException.class, () -> service.extract(contract, Map.of()))
                        .getErrorCode());
    }

    /**
     * 验证业务容器的 JSON 配置保留高精度小数及既有内容指纹。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void bootObjectMapperPreservesDecimalPrecisionAndFingerprint() throws Exception {
        var original = sample(Map.of("score", new BigDecimal("0.12345678901234567890123456789")));
        var restored = mapper.readValue(mapper.writeValueAsString(original), DataSample.class);
        assertEquals(original, restored);
        assertEquals(original.getContentHash(), restored.getContentHash());
        assertEquals(original.getPayload().get("score"), restored.getPayload().get("score"));
        assertTrue(validator.validate(restored).isEmpty());
    }

    /** 验证 Builder 经过受校验构造入口，复制输入集合并拒绝伪造指纹。 */
    @Test
    void builderUsesValidatedConstructionAndDefensiveCopies() {
        var items = new ArrayList<>(List.of("original"));
        var built = sample(Map.of("items", items));
        items.clear();
        assertEquals(List.of("original"), built.getPayload().get("items"));
        assertEquals(
                ErrorCode.INVALID_ARGUMENT,
                assertThrows(HubException.class, () -> DataSample.builder().build())
                        .getErrorCode());
        var mismatch =
                assertThrows(
                        HubException.class,
                        () ->
                                samples.create(
                                        DataSample.builder()
                                                .sampleId("s")
                                                .modality(Modality.TEXT)
                                                .split(DataSplit.EVAL)
                                                .sourceLineage(List.of())
                                                .tags(List.of())
                                                .payload(Map.of())
                                                .contentHash("0".repeat(64))
                                                .build()));
        assertEquals(ErrorCode.CONTENT_HASH_MISMATCH, mismatch.getErrorCode());
    }

    /**
     * 验证 Lombok 和 Jackson 配合后仍保持稳定的 JSON 字段名和必填标记。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void annotatedBeansKeepStableJsonPropertyNames() throws Exception {
        var mapping =
                FieldMapping.builder()
                        .sourcePath("/question")
                        .targetField("prompt")
                        .required(true)
                        .build();
        var json = mapper.readTree(mapper.writeValueAsString(mapping));
        assertEquals(3, json.size());
        assertEquals("/question", json.get("sourcePath").asText());
        assertEquals("prompt", json.get("targetField").asText());
        assertTrue(json.get("required").asBoolean());
        assertEquals(mapping, mapper.treeToValue(json, FieldMapping.class));
    }

    /**
     * 验证版本及血缘对象通过 Builder 创建后仍可完整恢复 JSON 数据。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void snapshotBuildersPreserveJsonRestoration() throws Exception {
        var snapshot =
                DatasetVersion.builder()
                        .versionId("v2")
                        .projectId("p")
                        .datasetId("d")
                        .version("2")
                        .contentHash("a".repeat(64))
                        .storageUri(URI.create("s3://hub/p/d/v2"))
                        .schemaJson("{}")
                        .parentVersionIds(List.of("v1"))
                        .build();
        var edge =
                LineageEdge.builder()
                        .projectId("p")
                        .parentVersionId("v1")
                        .childVersionId("v2")
                        .operation("normalize@1")
                        .runId("run-1")
                        .build();
        assertTrue(validator.validate(snapshot).isEmpty());
        assertTrue(validator.validate(edge).isEmpty());
        assertEquals(
                snapshot,
                mapper.readValue(mapper.writeValueAsString(snapshot), DatasetVersion.class));
        assertEquals(edge, mapper.readValue(mapper.writeValueAsString(edge), LineageEdge.class));
    }

    /**
     * 创建将问题字段映射为标准输入的测试契约。
     *
     * @return 测试字段映射契约。
     */
    private DataContract contract() {
        return DataContract.builder()
                .name("qa")
                .version("1")
                .fieldMappings(
                        List.of(
                                FieldMapping.builder()
                                        .sourcePath("/question")
                                        .targetField("prompt")
                                        .required(true)
                                        .build()))
                .build();
    }

    /**
     * 通过 Spring 注入的样本工厂创建带有内容指纹的测试样本。
     *
     * @param payload 待复制、规范化或提取的 JSON 载荷。
     * @return 当前场景使用的测试样本。
     */
    private DataSample sample(Map<String, Object> payload) {
        return samples.create(
                DataSample.builder()
                        .sampleId("s")
                        .modality(Modality.TEXT)
                        .split(DataSplit.EVAL)
                        .sourceLineage(List.of())
                        .tags(List.of())
                        .payload(payload)
                        .build());
    }

    // 不显式扫描或导入 core，服务必须通过流水线模块的自动配置清单注册。

    /** 测试专用的最小 Spring Boot 配置入口，依靠业务模块自动配置清单装配服务。 */
    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApplication {}
}
