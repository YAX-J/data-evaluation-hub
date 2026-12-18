package com.hub.eval.sut;

import com.hub.core.enums.SutCapability;
import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.core.dto.sut.SutConfig;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.exception.HubException;
import com.hub.core.model.DataSample;
import com.hub.core.spi.registry.PluginDescriptorProvider;
import com.hub.core.spi.sut.SutAdapter;
import com.hub.core.vo.sut.PredictionResult;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** 内置适配器共享的目录描述、配置验证与耗时工具。 */
abstract class AbstractSutAdapter implements SutAdapter, PluginDescriptorProvider {

    /** {@inheritDoc} */
    @Override
    public String canonicalConfigHash(SutConfig config) {
        return SutFingerprint.config(type(), config);
    }

    /** {@inheritDoc} */
    @Override
    public PredictionResult predict(DataSample sample, SutConfig config) {
        return predict(sample, config, () -> {
            throw SutCalls.failure("SUT_CREDENTIAL_UNAVAILABLE");
        });
    }

    /** {@inheritDoc} */
    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor(type(), "1.0.0", type(), "内置被测对象适配器",
                PluginKind.ADAPTER, PluginCapability.ADAPTER,
                Map.of("type", "object", "additionalProperties", false, "properties", configProperties()), capabilities());
    }

    /**
     * 声明允许的配置字段。
     *
     * @return 配置字段定义。
     */
    abstract Map<String, Object> configProperties();

    /**
     * 拒绝超出适配器声明的参数和类型，防止通过配置挂载秘密请求头。
     *
     * @param config 登记配置。
     */
    void validate(Map<String, Object> config) {
        if (!configProperties().keySet().containsAll(config.keySet())) {
            throw invalid();
        }
    }

    /**
     * 从指定字段读取有界可选字符串。
     *
     * @param config 运行配置。
     * @param name 字段名。
     * @return 可选值。
     */
    static String text(Map<String, Object> config, String name) {
        if (!config.containsKey(name)) {
            return null;
        }
        if (!(config.get(name) instanceof String value) || value.isBlank() || value.length() > 512) {
            throw invalid();
        }
        return value;
    }

    /**
     * 校验通用 JSONPath 配置。
     *
     * @param config 运行配置。
     */
    static void validateMapping(Map<String, Object> config) {
        try {
            for (String key : Set.of("requestPath", "responsePath")) {
                String path = text(config, key);
                if (path != null) {
                    LimitedJsonPath.validate(path);
                }
            }
            if (config.containsKey("requestTemplate")) {
                if (config.containsKey("requestPath") || !(config.get("requestTemplate") instanceof Map<?, ?> template)
                        || template.isEmpty() || template.size() > 32) {
                    throw invalid();
                }
                template.forEach((field, path) -> {
                    if (!(field instanceof String name) || !name.matches("[A-Za-z0-9_-]{1,128}")
                            || !(path instanceof String value) || value.length() > 512) {
                        throw invalid();
                    }
                    LimitedJsonPath.validate(value);
                });
            }
        } catch (RuntimeException exception) {
            throw invalid();
        }
    }

    /**
     * 将单调时钟耗时转换为毫秒。
     *
     * @param started 开始时间。
     * @return 毫秒耗时。
     */
    static long elapsed(long started) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    }

    /**
     * 生成安全的登记错误。
     *
     * @return 配置错误。
     */
    static HubException invalid() {
        return new HubException(ErrorCode.INVALID_ARGUMENT, "被测对象适配器配置不合法");
    }

    /**
     * 声明通用响应映射能力。
     *
     * @return 支持的能力。
     */
    Set<SutCapability> capabilities() {
        return Set.of(SutCapability.GENERATE, SutCapability.STRUCTURED);
    }
}
