package com.hub.eval.evaluator.sandbox;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 仅由部署者设定的 Docker 沙箱配置。 */
@Data
@ConfigurationProperties("hub.evaluation.sandbox")
public class SandboxProperties {

    /** 本机 Docker CLI 可执行文件。 */
    private String executable = "docker";

    /** 审计过的本地 Python 镜像，必须以 SHA-256 digest 固定。 */
    private String image;
}
