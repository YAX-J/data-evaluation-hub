package com.hub.core.dto.pipeline;

import jakarta.validation.constraints.Pattern;
import lombok.Data;
import lombok.NoArgsConstructor;

/** PII 脱敏参数，密钥只由执行服务配置。 */
@Data
@NoArgsConstructor
public class PrivacyRedactionConfig {

    /** 掩码、HMAC、认证加密或整行丢弃。 */
    @Pattern(regexp = "MASK|HASH|ENCRYPT|DROP")
    private String strategy = "MASK";
}
