package com.hub.pipeline.registry;
import com.hub.pipeline.service.registry.RuntimePluginCatalog;
import com.hub.pipeline.controller.registry.RuntimePluginController;
import com.hub.pipeline.config.AuthorizationProperties;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.*;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import com.hub.core.model.DataSample;
import com.hub.core.bo.pipeline.PipelineContext;
import java.util.*;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
/** 使用真实 Spring 插件实例验证目录发现、冲突与内部身份。 */
class RuntimePluginCatalogTest {
    /** 无插件时真实空目录，未配置及错误服务密钥都拒绝访问。 */
    @Test void emptyCatalogAndServiceGuard(){
        try(var c=new GenericApplicationContext()){
            c.refresh();var catalog=new RuntimePluginCatalog(c);assertTrue(catalog.list().isEmpty());
            var p=new AuthorizationProperties();var controller=new RuntimePluginController(p,catalog);
            assertEquals(503,assertThrows(ResponseStatusException.class,()->controller.list(null)).getStatusCode().value());
            p.setInternalToken("test-service-token-at-least-32-characters");
            assertEquals(403,assertThrows(ResponseStatusException.class,()->controller.list("bad")).getStatusCode().value());
            assertTrue(controller.list(p.getInternalToken()).isEmpty());
        }
    }
    /** 真实插件只读取元信息，不执行 apply。 */
    @Test void findsActualSpringProviderWithoutExecuting(){
        try(var c=new GenericApplicationContext()){
            c.registerBean("fixture",Fixture.class);c.refresh();
            assertEquals("fixture",new RuntimePluginCatalog(c).list().get(0).getPluginId());
        }
    }
    /** 同身份不同实现不能任选一个返回，能力和执行接口不匹配同样拒绝。 */
    @Test void rejectsDuplicateAndMismatchedCapabilities(){
        try(var c=new GenericApplicationContext()){
            c.registerBean("one",Fixture.class);c.registerBean("two",Duplicate.class);c.refresh();
            assertEquals(503,assertThrows(ResponseStatusException.class,()->new RuntimePluginCatalog(c).list()).getStatusCode().value());
        }
        try(var c=new GenericApplicationContext()){
            c.registerBean("wrong",Wrong.class);c.refresh();
            assertThrows(ResponseStatusException.class,()->new RuntimePluginCatalog(c).list());
        }
    }
    /** 仅在测试中部署的逐条插件。 */
    public static class Fixture implements RowOperator,PluginDescriptorProvider {
        /** {@inheritDoc} */ @Override public String id(){return "fixture";}
        /** {@inheritDoc} */ @Override public String version(){return "1";}
        /** {@inheritDoc} */ @Override public PluginDescriptor descriptor(){
            return new PluginDescriptor(id(),version(),"测试插件","",PluginKind.OPERATOR,PluginCapability.ROW,Map.of("type","object"));
        }
        /** {@inheritDoc} */ @Override public List<DataSample> apply(DataSample sample,PipelineContext context){throw new AssertionError("目录不能执行插件");}
    }
    /** 相同身份的另一个部署实现。 */ public static class Duplicate extends Fixture {}
    /** 错误声明批量能力的逐条插件。 */
    public static class Wrong extends Fixture {
        /** {@inheritDoc} */ @Override public PluginDescriptor descriptor(){
            return new PluginDescriptor(id(),version(),"测试插件","",PluginKind.OPERATOR,PluginCapability.BATCH,Map.of());
        }
    }
}
