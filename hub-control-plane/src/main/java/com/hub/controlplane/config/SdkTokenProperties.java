package com.hub.controlplane.config;

import java.time.Instant;
import java.util.Map;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 部署者配置的 SDK 账号令牌授权，只存储摘要及失效时间。 */
@Data
@ConfigurationProperties("hub.sdk-auth")
public class SdkTokenProperties {

    /** 公开令牌 ID 到部署授权的映射。 */
    private Map<String, Grant> tokens = Map.of();

    /** 独立令牌的当前授权。 */
    @Data
    public static class Grant {

        /** 已存在并启用的控制面账号 ID。 */
        private String subjectId;

        /** 完整令牌字符串的 SHA-256 十六进制摘要。 */
        @ToString.Exclude
        private String sha256;

        /** 允许换取新会话的截止时间。 */
        private Instant expiresAt;
    }
}
