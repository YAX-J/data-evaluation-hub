package com.hub.controlplane.service.dataset;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.model.DatasetVersion;
import com.hub.core.model.LineageEdge;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** 版本元数据服务测试，覆盖父版本引用、血缘自环、存储地址和模型恢复。 */
class DatasetVersionServiceTest {

    /** 待测或由测试容器注入的版本元数据规则校验服务。 */
    private final DatasetVersionService service = new DatasetVersionService();

    /** 满足格式约束的版本指纹测试值。 */
    private static final String HASH = "a".repeat(64);

    /** 用于测试版本元数据的稳定对象存储地址。 */
    private static final URI STORAGE = URI.create("s3://hub/project-1/dataset-1/v2/manifest.json");

    /**
     * 验证版本与血缘数据可以 JSON 恢复，父版本列表保持不可修改。
     *
     * @throws Exception 测试对象的 JSON 序列化或恢复失败时抛出。
     */
    @Test
    void versionsAndLineageRoundTripAsImmutableBeans() throws Exception {
        var parents = new ArrayList<>(List.of("v1"));
        var version = version(parents);
        var edge = validatedEdge("project-1", "v1", "v2", "pii-redaction@1", "run-1");
        var mapper = new ObjectMapper();
        assertEquals(
                version,
                mapper.readValue(mapper.writeValueAsString(version), DatasetVersion.class));
        assertEquals(edge, mapper.readValue(mapper.writeValueAsString(edge), LineageEdge.class));
        parents.clear();
        assertEquals(List.of("v1"), version.getParentVersionIds());
        assertThrows(
                UnsupportedOperationException.class, () -> version.getParentVersionIds().clear());
        assertDoesNotThrow(() -> version(List.of()));
    }

    /** 验证拒绝自引用、重复父版本以及缺失或非法的父版本列表。 */
    @Test
    void rejectsSelfAndDuplicateParentVersionsAndMissingParentLists() {
        for (List<String> parents : List.of(List.of("v2"), List.of("v1", "v1"))) {
            assertEquals(
                    ErrorCode.INVALID_LINEAGE,
                    assertThrows(HubException.class, () -> version(parents)).getErrorCode());
        }
        assertThrows(HubException.class, () -> version(null));
        assertThrows(HubException.class, () -> version(Arrays.asList((String) null)));
        assertThrows(HubException.class, () -> version(List.of(" ")));
    }

    /**
     * 验证版本指纹必须满足非空及 SHA-256 小写十六进制格式。
     *
     * @param hash 用于测试的内容指纹。
     */
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                " ",
                "short",
                "A012",
                "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
            })
    void validatesSnapshotFingerprint(String hash) {
        assertEquals(
                ErrorCode.INVALID_ARGUMENT,
                assertThrows(
                                HubException.class,
                                () ->
                                        validatedVersion(
                                                "v2", "p", "d", "2", hash, STORAGE, "{}",
                                                List.of()))
                        .getErrorCode());
    }

    /**
     * 验证拒绝相对存储地址及携带凭证、查询参数或片段的地址。
     *
     * @param uri 用于校验的存储位置。
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "relative/path",
                "https://user:secret@example.com/data",
                "s3://bucket/data?token=x",
                "s3://bucket/data#fragment"
            })
    void rejectsNonAbsoluteAndCredentialBearingStorageUris(String uri) {
        assertThrows(
                HubException.class,
                () ->
                        validatedVersion(
                                "v2", "p", "d", "2", HASH, URI.create(uri), "{}", List.of()));
    }

    /** 验证版本标识、项目、数据集、版本名称、存储位置和结构说明均为必填。 */
    @Test
    void requiresSnapshotIdentityTenantDatasetVersionStorageAndSchema() {
        List<Runnable> invalid =
                List.of(
                        () -> validatedVersion(null, "p", "d", "2", HASH, STORAGE, "{}", List.of()),
                        () ->
                                validatedVersion(
                                        "v2", null, "d", "2", HASH, STORAGE, "{}", List.of()),
                        () -> validatedVersion("v2", "p", " ", "2", HASH, STORAGE, "{}", List.of()),
                        () -> validatedVersion("v2", "p", "d", " ", HASH, STORAGE, "{}", List.of()),
                        () -> validatedVersion("v2", "p", "d", "2", HASH, null, "{}", List.of()),
                        () ->
                                validatedVersion(
                                        "v2", "p", "d", "2", HASH, STORAGE, null, List.of()));
        for (Runnable construct : invalid) {
            assertEquals(
                    ErrorCode.INVALID_ARGUMENT,
                    assertThrows(HubException.class, construct::run).getErrorCode());
        }
    }

    /** 验证血缘必须包含项目、不同端点、生产操作和运行标识。 */
    @Test
    void lineageRequiresTenantDistinctEndpointsAndProducingOperationAndRun() {
        assertEquals(
                ErrorCode.INVALID_LINEAGE,
                assertThrows(
                                HubException.class,
                                () -> validatedEdge("p", "v1", "v1", "normalize@1", "run"))
                        .getErrorCode());
        List<Runnable> invalid =
                List.of(
                        () -> validatedEdge(null, "v1", "v2", "normalize@1", "run"),
                        () -> validatedEdge("p", " ", "v2", "normalize@1", "run"),
                        () -> validatedEdge("p", "v1", null, "normalize@1", "run"),
                        () -> validatedEdge("p", "v1", "v2", " ", "run"),
                        () -> validatedEdge("p", "v1", "v2", "normalize@1", null));
        for (Runnable construct : invalid) {
            assertEquals(
                    ErrorCode.INVALID_ARGUMENT,
                    assertThrows(HubException.class, construct::run).getErrorCode());
        }
    }

    /**
     * 构建版本测试对象并显式执行控制面的元数据规则校验。
     *
     * @param id 测试对象的标识。
     * @param project 测试数据所属的项目标识。
     * @param dataset 测试数据所属的数据集标识。
     * @param version 用于复现的版本名称。
     * @param hash 用于测试的内容指纹。
     * @param uri 用于校验的存储位置。
     * @param schema 用于构造版本的数据结构说明。
     * @param parents 测试版本的来源父版本列表。
     * @return 通过元数据规则检查的版本对象。
     */
    private DatasetVersion validatedVersion(
            String id,
            String project,
            String dataset,
            String version,
            String hash,
            URI uri,
            String schema,
            List<String> parents) {
        var model = new DatasetVersion(id, project, dataset, version, hash, uri, schema, parents);
        service.validateVersion(model);

        return model;
    }

    /**
     * 构建血缘测试对象并显式执行单边规则校验。
     *
     * @param project 测试数据所属的项目标识。
     * @param parent 来源父版本标识。
     * @param child 产生的子版本标识。
     * @param operation 产生子版本的操作及其版本，例如 normalize@1。
     * @param run 测试操作的运行标识。
     * @return 通过单边规则检查的血缘对象。
     */
    private LineageEdge validatedEdge(
            String project,
            String parent,
            String child,
            String operation,
            String run) {
        var model = new LineageEdge(project, parent, child, operation, run);
        service.validateLineage(model);

        return model;
    }

    /**
     * 按给定父版本列表构建测试版本，并显式执行元数据规则校验。
     *
     * @param parents 测试版本的来源父版本列表。
     * @return 通过校验的测试版本。
     */
    private DatasetVersion version(List<String> parents) {
        return validatedVersion(
                "v2", "project-1", "dataset-1", "2.0", HASH, STORAGE, "{}", parents);
    }
}
