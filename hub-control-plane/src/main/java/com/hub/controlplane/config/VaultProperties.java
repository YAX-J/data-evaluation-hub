package com.hub.controlplane.config;

import java.util.HashMap;
import java.util.Map;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 托管主密钥从部署配置注入，禁止记录到日志。 */
@Data
@Validated
@ConfigurationProperties("hub.vault")
public class VaultProperties {

    /** 未明确启用时关闭加密写入。 */
    private boolean enabled;

    /** 新写入使用的密钥标识。 */
    private String activeKeyId = "v1";

    /** Base64 编码的三十二字节主密钥环。 */
    @ToString.Exclude
    private Map<String, String> keys = new HashMap<>();
}
