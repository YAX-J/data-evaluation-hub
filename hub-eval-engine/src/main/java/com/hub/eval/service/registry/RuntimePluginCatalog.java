package com.hub.eval.service.registry;

import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.EvalMode;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.spi.eval.Evaluator;
import com.hub.core.spi.eval.PairwiseEvaluator;
import com.hub.core.spi.eval.PointwiseEvaluator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import com.hub.core.spi.sut.SutAdapter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.ClassUtils;
import org.springframework.web.server.ResponseStatusException;

/** 仅发现已部署的 Spring/SPI 插件，目录查询不执行插件。 */
@Service
@RequiredArgsConstructor
public class RuntimePluginCatalog {

    /** 已初始化的受信 Spring 容器。 */
    private final ApplicationContext context;

    /**
     * 汇总真实实现；重复身份、缺少声明或类型冲突时关闭目录。
     *
     * @return 稳定排序的真实目录，未安装插件则为空。
     */
    public List<PluginDescriptor> list() {
        try {
            Map<String, Object> instances = new LinkedHashMap<>();
            collect(Evaluator.class, instances);
            collect(PointwiseEvaluator.class, instances);
            collect(PairwiseEvaluator.class, instances);
            collect(SutAdapter.class, instances);
            Map<String, PluginDescriptor> result = new TreeMap<>();
            for (Object value : instances.values()) {
                if (!(value instanceof PluginDescriptorProvider provider)) {
                    throw new IllegalArgumentException();
                }

                var descriptor = Objects.requireNonNull(provider.descriptor());
                boolean valid =
                        (value instanceof Evaluator ev
                                        && ev.id().equals(descriptor.getPluginId())
                                        && ev.version().equals(descriptor.getVersion())
                                        && descriptor.getKind() == PluginKind.EVALUATOR
                                        && ((value instanceof PointwiseEvaluator
                                                        && !(value instanceof PairwiseEvaluator)
                                                        && ev.evalMode() == EvalMode.POINTWISE
                                                        && descriptor.getCapability()
                                                                == PluginCapability.POINTWISE)
                                                || (value instanceof PairwiseEvaluator
                                                        && !(value instanceof PointwiseEvaluator)
                                                        && ev.evalMode() == EvalMode.PAIRWISE
                                                        && descriptor.getCapability()
                                                                == PluginCapability.PAIRWISE)))
                                || (value instanceof SutAdapter adapter
                                        && adapter.type().equals(descriptor.getPluginId())
                                        && descriptor.getKind() == PluginKind.ADAPTER
                                        && descriptor.getCapability() == PluginCapability.ADAPTER);

                if (!valid
                        || result.putIfAbsent(
                                        descriptor.getKind()
                                                + ":"
                                                + descriptor.getPluginId()
                                                + ":"
                                                + descriptor.getVersion(),
                                        descriptor)
                                != null) {
                    throw new IllegalArgumentException();
                }
            }

            return List.copyOf(result.values());
        } catch (RuntimeException | ServiceConfigurationError exception) {
            // 不把插件异常原因（可能含配置）输出到响应或日志。
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "插件目录声明不可用");
        }
    }

    /**
     * 同时读取 Spring 及 ServiceLoader，按实际实现类合并同一受信部署。
     *
     * @param type 具体执行接口。
     * @param target 去重容器。
     * @param <T> 执行类型。
     */
    private <T> void collect(Class<T> type, Map<String, Object> target) {
        context.getBeansOfType(type)
                .values()
                .forEach(value -> register(target, value));
        ServiceLoader.load(type).forEach(value -> register(target, value));
    }

    /**
     * 查找快照绑定的评判器版本。
     *
     * @param id 固定插件标识。
     * @param version 固定版本。
     * @return 已部署评判器。
     */
    public Evaluator evaluator(String id, String version) {
        Map<String, Object> instances = new LinkedHashMap<>();
        collect(Evaluator.class, instances);
        collect(PointwiseEvaluator.class, instances);
        collect(PairwiseEvaluator.class, instances);
        var value = instances.get("EVALUATOR:" + id + ":" + version);
        if (value instanceof Evaluator evaluator) {
            return evaluator;
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "冻结评判器未部署");
    }

    /**
     * 同一个类可提供多个不同指标，同名同版本的不同实现必须拒绝。
     *
     * @param target 已发现的插件。
     * @param value 当前插件对象。
     */
    private void register(Map<String, Object> target, Object value) {
        if (!(value instanceof PluginDescriptorProvider provider)) {
            throw new IllegalArgumentException();
        }
        var descriptor = Objects.requireNonNull(provider.descriptor());
        String key = descriptor.getKind() + ":" + descriptor.getPluginId() + ":" + descriptor.getVersion();
        Object existing = target.putIfAbsent(key, value);
        if (existing != null && existing != value
                && (ClassUtils.getUserClass(existing) != ClassUtils.getUserClass(value)
                    || !descriptor.equals(((PluginDescriptorProvider) existing).descriptor()))) {
            throw new IllegalArgumentException();
        }
    }
}
