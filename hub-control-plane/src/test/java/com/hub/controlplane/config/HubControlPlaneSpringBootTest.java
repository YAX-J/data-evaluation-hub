package com.hub.controlplane.config;

import com.hub.controlplane.dataset.DatasetVersionService;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.model.DatasetVersion;
import com.hub.core.model.LineageEdge;
import jakarta.validation.ConstraintViolationException;
import java.net.URI;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = HubControlPlaneSpringBootTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
@RequiredArgsConstructor(onConstructor_ = @Autowired)
class HubControlPlaneSpringBootTest {
    private final DatasetVersionService service;

    @Test
    void autoConfiguredServiceRejectsInvalidMetadataBeforeItCanBePublished() {
        var version = new DatasetVersion("v2", "p", "d", "2", "a".repeat(64),
                URI.create("s3://hub/p/d/v2"), "{}", List.of("v1"));
        assertDoesNotThrow(() -> service.validateVersion(version));
        assertDoesNotThrow(() -> service.validateLineage(new LineageEdge("p", "v1", "v2", "normalize@1", "run")));
        assertThrows(ConstraintViolationException.class, () -> service.validateVersion(null));
        assertThrows(ConstraintViolationException.class, () -> service.validateLineage(null));
        assertEquals(ErrorCode.INVALID_LINEAGE, assertThrows(HubException.class,
                () -> service.validateLineage(new LineageEdge("p", "v2", "v2", "normalize@1", "run"))).getErrorCode());
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApplication {}
}
