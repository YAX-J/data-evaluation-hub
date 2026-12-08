package com.hub.pipeline.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.hub.core.bo.pipeline.PipelineContext;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.model.DataSample;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import com.hub.pipeline.config.AuthorizationProperties;
import com.hub.pipeline.controller.registry.RuntimePluginController;
import com.hub.pipeline.service.registry.RuntimePluginCatalog;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.web.server.ResponseStatusException;

/** 使用真实 Spring 插件实例验证目录发现、冲突与内部身份。 */
class RuntimePluginCatalogTest {

    /** Spring 容器为空时仍发现内置 SPI 插件，内部访问要求正确服务密钥。 */
    @Test
    void spiCatalogAndServiceGuard() {
        try (var context = new GenericApplicationContext()) {
            context.refresh();
            var catalog = new RuntimePluginCatalog(context);
            var deployed = catalog.list();
            assertTrue(deployed.stream().anyMatch(plugin -> plugin.getPluginId().startsWith("hub.")));
            var properties = new AuthorizationProperties();
            var controller = new RuntimePluginController(properties, catalog);
            assertEquals(
                    503,
                    assertThrows(ResponseStatusException.class, () -> controller.list(null))
                            .getStatusCode()
                            .value());
            properties.setInternalToken("test-service-token-at-least-32-characters");
            assertEquals(
                    403,
                    assertThrows(ResponseStatusException.class, () -> controller.list("bad"))
                            .getStatusCode()
                            .value());
            assertEquals(deployed, controller.list(properties.getInternalToken()));
        }
    }

    /** 真实插件只读取元信息，不执行 apply。 */
    @Test
    void findsActualSpringProviderWithoutExecuting() {
        try (var context = new GenericApplicationContext()) {
            context.registerBean("fixture", Fixture.class);
            context.refresh();
            assertEquals("fixture", new RuntimePluginCatalog(context).list().get(0).getPluginId());
        }
    }

    /** 同身份不同实现不能任选一个返回，能力和执行接口不匹配同样拒绝。 */
    @Test
    void rejectsDuplicateAndMismatchedCapabilities() {
        try (var context = new GenericApplicationContext()) {
            context.registerBean("one", Fixture.class);
            context.registerBean("two", Duplicate.class);
            context.refresh();
            assertEquals(
                    503,
                    assertThrows(
                                    ResponseStatusException.class,
                                    () -> new RuntimePluginCatalog(context).list())
                            .getStatusCode()
                            .value());
        }

        try (var context2 = new GenericApplicationContext()) {
            context2.registerBean("wrong", Wrong.class);
            context2.refresh();
            assertThrows(
                    ResponseStatusException.class, () -> new RuntimePluginCatalog(context2).list());
        }
    }

    /** 仅在测试中部署的逐条插件。 */
    public static class Fixture implements RowOperator, PluginDescriptorProvider {

        /** {@inheritDoc} */
        @Override
        public String id() {
            return "fixture";
        }

        /** {@inheritDoc} */
        @Override
        public String version() {
            return "1";
        }

        /** {@inheritDoc} */
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor(
                    id(),
                    version(),
                    "测试插件",
                    "",
                    PluginKind.OPERATOR,
                    PluginCapability.ROW,
                    Map.of("type", "object"));
        }

        /** {@inheritDoc} */
        @Override
        public List<DataSample> apply(DataSample sample, PipelineContext context) {
            throw new AssertionError("目录不能执行插件");
        }
    }

    /** 相同身份的另一个部署实现。 */
    public static class Duplicate extends Fixture {}

    /** 错误声明批量能力的逐条插件。 */
    public static class Wrong extends Fixture {

        /** {@inheritDoc} */
        @Override
        public PluginDescriptor descriptor() {
            return new PluginDescriptor(
                    id(),
                    version(),
                    "测试插件",
                    "",
                    PluginKind.OPERATOR,
                    PluginCapability.BATCH,
                    Map.of());
        }
    }
}
