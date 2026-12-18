package com.hub.eval.sut;

import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 评测服务专用部署配置，不接受项目用户修改。 */
@Data
@Validated
@ConfigurationProperties("hub.inference")
public class SutExecutionProperties {

    /** 允许访问私网服务的精确 origin，仅接受受信配置。 */
    private Set<String> privateOrigins = Set.of();

    /** 项目凭证引用绑定的可信 HTTPS 或 gRPC TLS origin。 */
    private Map<String, String> credentialOrigins = Map.of();

    /** 专用取密 HTTPS 源站。 */
    private URI credentialService;

    /** 专用 HMAC 服务密钥，与通用内部令牌分离。 */
    @ToString.Exclude
    private String signingKey;

    /** 每秒每项目的最大实际推理请求数。 */
    @Min(1)
    private int requestsPerSecond = 20;

    /** 单目标每秒上限，零表示沿用项目上限。 */
    @Min(0)
    private int targetRequestsPerSecond;

    /** 调度开关，便于先部署管理能力。 */
    private boolean workerEnabled = true;
}
