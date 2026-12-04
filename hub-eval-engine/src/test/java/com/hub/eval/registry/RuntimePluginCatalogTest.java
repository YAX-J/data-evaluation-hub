package com.hub.eval.registry;
import com.hub.eval.service.registry.RuntimePluginCatalog;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.*;
import com.hub.core.spi.eval.PointwiseEvaluator;
import com.hub.core.spi.sut.SutAdapter;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import com.hub.core.model.DataSample;
import com.hub.core.bo.eval.EvaluationContext;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.vo.sut.PredictionResult;
import com.hub.core.vo.eval.MetricScore;
import java.util.*;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
/** 评测目录只接受真实评测或适配 SPI，查询不能触发推理。 */
class RuntimePluginCatalogTest {
    /** 实际发现评测和适配器元信息，不调用任何推理方法。 */
    @Test void discoversEvaluatorAndAdapter(){
        try(var c=new GenericApplicationContext()){
            c.registerBean("metric",Metric.class);c.registerBean("adapter",Adapter.class);c.refresh();
            var list=new RuntimePluginCatalog(c).list();assertEquals(2,list.size());
            assertEquals(Set.of(PluginKind.ADAPTER,PluginKind.EVALUATOR),new HashSet<>(list.stream().map(PluginDescriptor::getKind).toList()));
        }
    }
    /** 模式不符合执行接口或同身份有不同实现时拒绝目录。 */
    @Test void rejectsIncorrectModeAndDuplicates(){
        try(var c=new GenericApplicationContext()){
            c.registerBean("wrong",Wrong.class);c.refresh();
            assertThrows(ResponseStatusException.class,()->new RuntimePluginCatalog(c).list());
        }
        try(var c=new GenericApplicationContext()){
            c.registerBean("one",Adapter.class);c.registerBean("two",Duplicate.class);c.refresh();
            assertThrows(ResponseStatusException.class,()->new RuntimePluginCatalog(c).list());
        }
    }
    /** 测试专用单点评测实现。 */
    public static class Metric implements PointwiseEvaluator,PluginDescriptorProvider {
        /** {@inheritDoc} */ @Override public String id(){return "metric";}
        /** {@inheritDoc} */ @Override public String version(){return "1";}
        /** {@inheritDoc} */ @Override public EvalMode evalMode(){return EvalMode.POINTWISE;}
        /** {@inheritDoc} */ @Override public PluginDescriptor descriptor(){
            return new PluginDescriptor(id(),version(),"测试指标","",PluginKind.EVALUATOR,PluginCapability.POINTWISE,Map.of("type","object"));
        }
        /** {@inheritDoc} */ @Override public MetricScore evaluate(DataSample s,PredictionResult p,EvaluationContext c){throw new AssertionError("不能执行评测");}
    }
    /** 错误声明评测模式的测试实现。 */
    public static class Wrong extends Metric {
        /** {@inheritDoc} */ @Override public EvalMode evalMode(){return EvalMode.PAIRWISE;}
    }
    /** 测试专用适配器实现。 */
    public static class Adapter implements SutAdapter,PluginDescriptorProvider {
        /** {@inheritDoc} */ @Override public String type(){return "adapter";}
        /** {@inheritDoc} */ @Override public PluginDescriptor descriptor(){
            return new PluginDescriptor(type(),"1","测试适配器","",PluginKind.ADAPTER,PluginCapability.ADAPTER,Map.of("type","object"));
        }
        /** {@inheritDoc} */ @Override public PredictionResult predict(DataSample s,SutConfig c){throw new AssertionError("不能执行推理");}
        /** {@inheritDoc} */ @Override public String canonicalConfigHash(SutConfig c){throw new AssertionError("不能计算执行配置");}
    }
    /** 相同身份的其他实现。 */ public static class Duplicate extends Adapter {}
}
