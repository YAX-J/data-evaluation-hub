package com.hub.eval.sut;

import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.spi.sut.SutAdapter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import org.springframework.stereotype.Component;

/** 统一选择部署的 Spring 或 Java SPI 适配器。 */
@Component
public class SutAdapters {

    /** 按稳定标识索引的适配器。 */
    private final Map<String, SutAdapter> adapters;

    /** 出站地址策略。 */
    private final SutEndpointPolicy endpoints;

    /**
     * 加载已部署实现并拒绝重复适配器身份。
     *
     * @param springAdapters Spring 管理的实现。
     * @param endpoints 出站地址策略。
     */
    public SutAdapters(List<SutAdapter> springAdapters, SutEndpointPolicy endpoints) {
        Map<String, SutAdapter> found = new LinkedHashMap<>();
        springAdapters.forEach(value -> register(found, value));
        ServiceLoader.load(SutAdapter.class).forEach(value -> register(found, value));
        this.adapters = Map.copyOf(found);
        this.endpoints = endpoints;
    }

    /**
     * 得到明确登记的运行时实现。
     *
     * @param id 稳定类型标识。
     * @return 适配器。
     */
    public SutAdapter require(String id) {
        var adapter = adapters.get(id);
        if (adapter == null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "被测对象适配器未部署");
        }
        return adapter;
    }

    /**
     * 查询是否存在某类型，允许调用方进一步解析项目登记标识。
     *
     * @param id 稳定类型标识。
     * @return 是否直接命中运行时实现。
     */
    public boolean contains(String id) {
        return adapters.containsKey(id);
    }

    /**
     * 在登记或任务开始时检查适配器配置与出站准入。
     *
     * @param id 适配器标识。
     * @param config 固定调用配置。
     */
    public void validate(String id, SutConfig config) {
        var adapter = require(id);
        if (adapter instanceof AbstractSutAdapter builtIn) {
            builtIn.validate(config.getParameters());
        } else if (!config.getParameters().isEmpty() || config.getCredentialRef() != null) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "此 Java SPI 适配器未声明可登记的调用参数");
        }
        endpoints.requireCredentialDestination(config);
        endpoints.resolve(config.getEndpoint(), adapter instanceof GrpcSutAdapter, config.getCredentialRef() != null);
    }

    /**
     * 按实际部署身份登记适配器。
     *
     * @param target 适配器索引。
     * @param value 已加载的实现。
     */
    private void register(Map<String, SutAdapter> target, SutAdapter value) {
        var existing = target.putIfAbsent(value.type(), value);
        if (existing != null && existing.getClass() != value.getClass()) {
            throw new IllegalStateException("重复的 SUT 适配器类型");
        }
    }
}
