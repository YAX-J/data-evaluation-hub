package com.hub.sdk.starter;

import java.net.URI;
import java.time.Duration;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 业务应用的项目网关连接和临时本地被测端点配置。 */
@Data
@ConfigurationProperties("hub.sdk")
public class HubSdkProperties {

    /** 网关根地址，缺省时不自动创建 HubClient。 */
    private URI baseUrl;

    /** 每次请求的最大耗时。 */
    private Duration requestTimeout = Duration.ofSeconds(15);

    /** 最大业务请求尝试次数。 */
    private int maxAttempts = 3;

    /** 控制面部署授权的 SDK 令牌。 */
    @ToString.Exclude
    private String apiToken;

    /** 可选的账号登录名。 */
    private String username;

    /** 可选的账号密码。 */
    @ToString.Exclude
    private String password;

    /** 调用方已持有的 HUB_SESSION 原值。 */
    @ToString.Exclude
    private String sessionId;

    /** 已持有会话的配套令牌。 */
    @ToString.Exclude
    private String csrfToken;

    /** 本地被测端点配置。 */
    private final Target target = new Target();

    /** 显式临时打开业务应用的被测目标。 */
    @Data
    public static class Target {

        /** 默认为关闭。 */
        private boolean enabled;

        /** 配置到数据评测中心凭证库的独立 Bearer 令牌。 */
        @ToString.Exclude
        private String token;

        /** 从应用启动算起的联调窗口。 */
        private Duration ttl = Duration.ofHours(1);
    }
}
