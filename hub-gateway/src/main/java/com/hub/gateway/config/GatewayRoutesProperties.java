package com.hub.gateway.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 网关路由的强类型配置，支持直连地址和服务发现地址。 */
@Data
@Validated
@ConfigurationProperties(prefix = "hub.gateway")
public class GatewayRoutesProperties {

    /** 控制面目标；生产按服务名发现，本地可覆盖为 HTTP 地址。 */
    @NotBlank
    @Pattern(regexp = "(?:https?|lb)://[^\\s]+")
    private String controlPlaneUri = "lb://hub-control-plane";

    /** 数据加工服务目标地址。 */
    @NotBlank
    @Pattern(regexp = "(?:https?|lb)://[^\\s]+")
    private String pipelineUri = "lb://hub-pipeline";

    /** 评测服务目标地址。 */
    @NotBlank
    @Pattern(regexp = "(?:https?|lb)://[^\\s]+")
    private String evalEngineUri = "lb://hub-eval-engine";

    /** 建立上游连接的最大等待时间，单位毫秒。 */
    @Min(1)
    private int connectTimeoutMillis = 3000;

    /** 等待上游响应的最大时间；长任务必须返回任务标识，单位毫秒。 */
    @Min(1)
    private int responseTimeoutMillis = 30000;
}
