package com.hub.controlplane.dataset;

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

import static org.junit.jupiter.api.Assertions.*;

class DatasetVersionServiceTest {
    private final DatasetVersionService service = new DatasetVersionService();
    private static final String HASH = "a".repeat(64);
    private static final URI STORAGE = URI.create("s3://hub/project-1/dataset-1/v2/manifest.json");

    @Test
    void versionsAndLineageRoundTripAsImmutableBeans() throws Exception {
        var parents = new ArrayList<>(List.of("v1"));
        var version = version(parents);
        var edge = validatedEdge("project-1", "v1", "v2", "pii-redaction@1", "run-1");
        var mapper = new ObjectMapper();
        assertEquals(version, mapper.readValue(mapper.writeValueAsString(version), DatasetVersion.class));
        assertEquals(edge, mapper.readValue(mapper.writeValueAsString(edge), LineageEdge.class));
        parents.clear();
        assertEquals(List.of("v1"), version.getParentVersionIds());
        assertThrows(UnsupportedOperationException.class, () -> version.getParentVersionIds().clear());
        assertDoesNotThrow(() -> version(List.of()));
    }

    @Test
    void rejectsSelfAndDuplicateParentVersionsAndMissingParentLists() {
        for (List<String> parents : List.of(List.of("v2"), List.of("v1", "v1"))) {
            assertEquals(ErrorCode.INVALID_LINEAGE,
                    assertThrows(HubException.class, () -> version(parents)).getErrorCode());
        }
        assertThrows(HubException.class, () -> version(null));
        assertThrows(HubException.class, () -> version(Arrays.asList((String) null)));
        assertThrows(HubException.class, () -> version(List.of(" ")));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "short", "A012", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
    void validatesSnapshotFingerprint(String hash) {
        assertEquals(ErrorCode.INVALID_ARGUMENT, assertThrows(HubException.class,
                () -> validatedVersion("v2", "p", "d", "2", hash, STORAGE, "{}", List.of())).getErrorCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"relative/path", "https://user:secret@example.com/data", "s3://bucket/data?token=x",
            "s3://bucket/data#fragment"})
    void rejectsNonAbsoluteAndCredentialBearingStorageUris(String uri) {
        assertThrows(HubException.class,
                () -> validatedVersion("v2", "p", "d", "2", HASH, URI.create(uri), "{}", List.of()));
    }

    @Test
    void requiresSnapshotIdentityTenantDatasetVersionStorageAndSchema() {
        List<Runnable> invalid = List.of(
                () -> validatedVersion(null, "p", "d", "2", HASH, STORAGE, "{}", List.of()),
                () -> validatedVersion("v2", null, "d", "2", HASH, STORAGE, "{}", List.of()),
                () -> validatedVersion("v2", "p", " ", "2", HASH, STORAGE, "{}", List.of()),
                () -> validatedVersion("v2", "p", "d", " ", HASH, STORAGE, "{}", List.of()),
                () -> validatedVersion("v2", "p", "d", "2", HASH, null, "{}", List.of()),
                () -> validatedVersion("v2", "p", "d", "2", HASH, STORAGE, null, List.of()));
        for (Runnable construct : invalid) {
            assertEquals(ErrorCode.INVALID_ARGUMENT, assertThrows(HubException.class, construct::run).getErrorCode());
        }
    }

    @Test
    void lineageRequiresTenantDistinctEndpointsAndProducingOperationAndRun() {
        assertEquals(ErrorCode.INVALID_LINEAGE, assertThrows(HubException.class,
                () -> validatedEdge("p", "v1", "v1", "normalize@1", "run")).getErrorCode());
        List<Runnable> invalid = List.of(
                () -> validatedEdge(null, "v1", "v2", "normalize@1", "run"),
                () -> validatedEdge("p", " ", "v2", "normalize@1", "run"),
                () -> validatedEdge("p", "v1", null, "normalize@1", "run"),
                () -> validatedEdge("p", "v1", "v2", " ", "run"),
                () -> validatedEdge("p", "v1", "v2", "normalize@1", null));
        for (Runnable construct : invalid) {
            assertEquals(ErrorCode.INVALID_ARGUMENT, assertThrows(HubException.class, construct::run).getErrorCode());
        }
    }

    private DatasetVersion validatedVersion(String id, String project, String dataset, String version,
                                             String hash, URI uri, String schema, List<String> parents) {
        var model = new DatasetVersion(id, project, dataset, version, hash, uri, schema, parents);
        service.validateVersion(model);
        return model;
    }

    private LineageEdge validatedEdge(String project, String parent, String child, String operation, String run) {
        var model = new LineageEdge(project, parent, child, operation, run);
        service.validateLineage(model);
        return model;
    }

    private DatasetVersion version(List<String> parents) {
        return validatedVersion("v2", "project-1", "dataset-1", "2.0", HASH, STORAGE, "{}", parents);
    }
}
