package com.hub.controlplane.config;

import jakarta.validation.constraints.*;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** F2.1 安全配置；默认不创建账号，内部授权未配置密钥时拒绝调用。 */
@Data
@Validated
@ConfigurationProperties("hub.governance")
public class GovernanceProperties {
    /** 仅首次部署启用；初始化完成后应关闭。 */
    private boolean bootstrapEnabled;
    /** 首个管理员登录名。 */
    private String bootstrapUsername;
    /** 首个管理员显示名。 */
    private String bootstrapName;
    /** 首个管理员邮箱。 */
    private String bootstrapEmail;
    /** 首个管理员密码，禁止输出。 */
    @ToString.Exclude
    private String bootstrapPassword;
    /** 服务间授权密钥，至少三十二位，禁止输出。 */
    @ToString.Exclude
    private String internalToken;
    /** 生产默认启用安全 Cookie；本机 HTTP 调试需显式关闭。 */
    private boolean secureCookies = true;
}
