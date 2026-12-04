package com.hub.controlplane;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;

/** hub-control-plane 服务的独立启动入口，仅扫描本服务的业务组件。 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
public class HubControlPlaneApplication {

    /**
     * 启动独立 HTTP 服务，通过配置选择本地直连或 Nacos 服务发现。
     *
     * @param args 命令行配置参数。
     */
    public static void main(String[] args) {
        SpringApplication.run(HubControlPlaneApplication.class, args);
    }
}
