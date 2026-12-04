package com.hub.pipeline.config;

import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 服务间授权的强类型配置，未配置密钥时业务访问拒绝放行。 */
@Data
@ConfigurationProperties("hub.authorization")
public class AuthorizationProperties {

    /** 至少三十二位的受控服务密钥，不进入日志。 */
    @ToString.Exclude
    private String internalToken;
}
