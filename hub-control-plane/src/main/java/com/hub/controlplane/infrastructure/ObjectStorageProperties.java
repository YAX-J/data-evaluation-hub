package com.hub.controlplane.infrastructure;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 当前服务的 S3 兼容对象存储连接配置，凭证由运行环境提供。 */
@Data
@Validated
@ConfigurationProperties(prefix = "hub.object-storage")
public class ObjectStorageProperties {

    /** S3 API 地址，包含 HTTP 或 HTTPS 协议；控制台地址不能用于此处。 */
    @NotBlank
    @Pattern(regexp = "https?://[^\\s]+")
    private String endpoint;

    /** 当前服务的访问身份，不使用浏览器登录会话。 */
    @NotBlank
    @ToString.Exclude
    private String accessKey;

    /** 当前服务的访问密钥，不输出到对象字符串或健康响应。 */
    @NotBlank
    @ToString.Exclude
    private String secretKey;

    /** 保存不可变数据分片与清单的专用私有桶。 */
    @NotBlank
    private String bucket = "hub-datasets";
}
