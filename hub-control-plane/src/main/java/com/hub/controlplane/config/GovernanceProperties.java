package com.hub.controlplane.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** F2.1 安全配置；默认不创建账号，内部授权未配置密钥时拒绝调用。 */
@Data
@Validated
@ConfigurationProperties("hub.governance")
public class GovernanceProperties {

    /** 同实例同项目的内部 HTTP 预占事务并发上限，零表示不在事务外排队。 */
    @Min(0)
    @Max(32)
    private int reservationConcurrency = 2;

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

    /** 是否允许自助创建普通账号，默认由组织管理员创建账号。 */
    private boolean selfRegistrationEnabled;

    /**
     * 已废弃的全平台共享服务密钥。
     *
     * <p>仅为兼容历史配置绑定而保留，任何内部接口都不再接受该值；新部署必须使用
     * {@link #serviceTokens} 按调用方配置，避免任一服务被攻破后冒充其他调用方。
     */
    @Deprecated
    @ToString.Exclude
    private String internalToken;

    /**
     * 按调用方标识维护的服务密钥列表，键为 {@code hub-pipeline} / {@code hub-eval-engine}。
     *
     * <p>列表支持双密钥轮换窗口：只要命中任意一项即通过，列表首项同时作为控制面访问该服务
     * 插件目录时使用的出站活动密钥。任何值都禁止写入日志或响应。
     */
    @ToString.Exclude
    private Map<String, List<String>> serviceTokens = new LinkedHashMap<>();

    /** 生产默认启用安全 Cookie；本机 HTTP 调试需显式关闭。 */
    private boolean secureCookies = true;

    /**
     * 读取指定调用方配置的密钥列表，避免调用方直接处理空值。
     *
     * @param callerId 调用方标识。
     * @return 已配置密钥列表；未配置时为空列表。
     */
    public List<String> configuredTokens(String callerId) {
        List<String> values = serviceTokens.get(callerId);

        return values == null ? List.of() : values;
    }
}
