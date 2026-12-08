package com.hub.controlplane.service.auth;

import java.util.Arrays;
import java.util.Optional;

/**
 * 控制面内部接口允许的静态服务调用方标识。
 *
 * <p>枚举值是部署配置 {@code hub.governance.service-tokens} 的稳定键，也是
 * {@code X-Hub-Service} 请求头唯一允许的取值；未知值不会被当成新调用方，而是直接拒绝。
 */
public enum InternalCaller {

    /** 数据加工服务，负责流水线协议与加工类异步任务。 */
    PIPELINE("hub-pipeline"),

    /** 评测引擎，负责推理、报告、门禁证据与难例回流。 */
    EVAL_ENGINE("hub-eval-engine");

    /** 与配置键和请求头一致的稳定服务标识。 */
    private final String serviceId;

    /**
     * 创建调用方枚举。
     *
     * @param serviceId 稳定服务标识。
     */
    InternalCaller(String serviceId) {
        this.serviceId = serviceId;
    }

    /**
     * 读取稳定服务标识。
     *
     * @return 配置键与请求头使用的标识。
     */
    public String getServiceId() {
        return serviceId;
    }

    /**
     * 判断给定标识是否精确对应当前调用方，不接受空白或大小写变体。
     *
     * @param value 请求头中的原始标识。
     * @return 完全一致时为真。
     */
    public boolean matches(String value) {
        return serviceId.equals(value);
    }

    /**
     * 把请求头中的原始标识解析为已知调用方。
     *
     * @param value 请求头中的原始标识。
     * @return 已知调用方；缺失或未知时为空。
     */
    public static Optional<InternalCaller> from(String value) {
        if (value == null) {
            return Optional.empty();
        }

        return Arrays.stream(values())
                .filter(caller -> caller.serviceId.equals(value))
                .findFirst();
    }

    /**
     * 生成可安全写入审计日志的调用方名称，未知标识统一收敛为 {@code unknown}。
     *
     * @param value 请求头中的原始标识。
     * @return 已知服务标识或 {@code unknown}，不回显任意外部文本。
     */
    public static String auditName(String value) {
        return from(value)
                .map(InternalCaller::getServiceId)
                .orElse("unknown");
    }
}
