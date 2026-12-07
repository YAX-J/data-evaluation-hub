package com.hub.pipeline.service.registry;

import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.spi.pipeline.BatchOperator;
import com.hub.core.spi.pipeline.DataOperator;
import com.hub.core.spi.pipeline.RowOperator;
import com.hub.core.spi.registry.PluginDescriptorProvider;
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
            Map<Class<?>, Object> instances = new LinkedHashMap<>();
            collect(DataOperator.class, instances);
            collect(RowOperator.class, instances);
            collect(BatchOperator.class, instances);
            Map<String, PluginDescriptor> result = new TreeMap<>();
            for (Object value : instances.values()) {
                if (!(value instanceof PluginDescriptorProvider provider)) {
                    throw new IllegalArgumentException();
                }

                var descriptor = Objects.requireNonNull(provider.descriptor());
                boolean valid =
                        value instanceof DataOperator op
                                && op.id().equals(descriptor.getPluginId())
                                && op.version().equals(descriptor.getVersion())
                                && descriptor.getKind() == PluginKind.OPERATOR
                                && ((value instanceof RowOperator
                                                && !(value instanceof BatchOperator)
                                                && descriptor.getCapability()
                                                        == PluginCapability.ROW)
                                        || (value instanceof BatchOperator
                                                && !(value instanceof RowOperator)
                                                && descriptor.getCapability()
                                                        == PluginCapability.BATCH));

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
     * 解析真实部署的执行实例，先校验完整目录以拒绝重复或冲突身份。
     *
     * @param pluginId 冻结的运行时标识。
     * @param version 冻结的实现版本。
     * @return 当前真实算子实例。
     */
    public DataOperator resolve(String pluginId, String version) {
        list();
        var instances = new LinkedHashMap<Class<?>, Object>();
        collect(DataOperator.class, instances);
        collect(RowOperator.class, instances);
        collect(BatchOperator.class, instances);

        return instances.values().stream()
                .filter(DataOperator.class::isInstance)
                .map(DataOperator.class::cast)
                .filter(value -> value.id().equals(pluginId) && value.version().equals(version))
                .findFirst()
                .orElseThrow(
                        () ->
                                new ResponseStatusException(
                                        HttpStatus.SERVICE_UNAVAILABLE, "冻结算子版本当前未部署"));
    }

    /**
     * 同时读取 Spring 及 ServiceLoader，按实际实现类合并同一受信部署。
     *
     * @param type 具体执行接口。
     * @param target 去重容器。
     * @param <T> 执行类型。
     */
    private <T> void collect(Class<T> type, Map<Class<?>, Object> target) {
        context.getBeansOfType(type)
                .values()
                .forEach(
                        value -> {
                            Class<?> implementation = ClassUtils.getUserClass(value);
                            Object existing = target.putIfAbsent(implementation, value);

                            if (existing != null
                                    && existing != value
                                    && (!(existing instanceof PluginDescriptorProvider descriptor)
                                            || !(value
                                                    instanceof PluginDescriptorProvider descriptor2)
                                            || !Objects.equals(
                                                    descriptor.descriptor(),
                                                    descriptor2.descriptor()))) {
                                throw new IllegalArgumentException();
                            }
                        });
        ServiceLoader.load(type).stream()
                .forEach(
                        provider ->
                                target.computeIfAbsent(provider.type(), ignored -> provider.get()));
    }
}
