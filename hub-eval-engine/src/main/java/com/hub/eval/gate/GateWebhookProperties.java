package com.hub.eval.gate;

import java.net.URI;
import java.util.Map;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 每个 Webhook 独立绑定已批准的项目、策略和外部目标。 */
@Data
@ConfigurationProperties("hub.gate.ci")
public class GateWebhookProperties {

    /** 对 CI 回写公开的 Hub 页面基地址。 */
    private URI reportBaseUrl;

    /** 用部署标识选择固定授权。 */
    private Map<String, Binding> bindings = Map.of();

    /** Webhook 身份与回写权限配置。 */
    @Data
    public static class Binding {

        /** 受支持的来源 gitlab 或 jenkins。 */
        private String provider;

        /** CI 可访问的 Hub 项目。 */
        private String projectId;

        /** CI 可执行的 Hub 门禁策略。 */
        private String policyId;

        /** 专用签名或 Webhook 令牌。 */
        @ToString.Exclude
        private String secret;

        /** GitLab 固定服务基地址。 */
        private URI gitlabUrl;

        /** GitLab 固定数字项目标识。 */
        private String gitlabProjectId;

        /** GitLab 评论 API 凭证。 */
        @ToString.Exclude
        private String gitlabToken;

        /** Jenkins 固定作业地址，不能由载荷提供。 */
        private URI jenkinsJobUrl;

        /** Jenkins API 用户。 */
        private String jenkinsUser;

        /** Jenkins API 凭证。 */
        @ToString.Exclude
        private String jenkinsToken;
    }
}
