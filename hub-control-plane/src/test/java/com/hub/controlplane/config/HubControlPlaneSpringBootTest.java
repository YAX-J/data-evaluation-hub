package com.hub.controlplane.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.hub.controlplane.service.dataset.DatasetVersionService;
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

/** 控制面容器集成测试，验证自动注册的元数据服务及方法参数校验。 */
@SpringBootTest(
        classes = HubControlPlaneSpringBootTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
@RequiredArgsConstructor(onConstructor_ = @Autowired)
class HubControlPlaneSpringBootTest {

    /** 待测或由测试容器注入的版本元数据规则校验服务。 */
    private final DatasetVersionService service;

    /** 验证控制面自动注册服务，并在业务调用中拒绝空参数和无效血缘。 */
    @Test
    void autoConfiguredServiceRejectsInvalidMetadataBeforeItCanBePublished() {
        var version =
                new DatasetVersion(
                        "v2",
                        "p",
                        "d",
                        "2",
                        "a".repeat(64),
                        URI.create("s3://hub/p/d/v2"),
                        "{}",
                        List.of("v1"));
        assertDoesNotThrow(() -> service.validateVersion(version));
        assertDoesNotThrow(
                () ->
                        service.validateLineage(
                                new LineageEdge("p", "v1", "v2", "normalize@1", "run")));
        assertThrows(ConstraintViolationException.class, () -> service.validateVersion(null));
        assertThrows(ConstraintViolationException.class, () -> service.validateLineage(null));
        assertEquals(
                ErrorCode.INVALID_LINEAGE,
                assertThrows(
                                HubException.class,
                                () ->
                                        service.validateLineage(
                                                new LineageEdge(
                                                        "p", "v2", "v2", "normalize@1", "run")))
                        .getErrorCode());
    }

    /** 测试专用的最小 Spring Boot 配置入口，依靠业务模块自动配置清单装配服务。 */
    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApplication {}
}
