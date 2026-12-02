package com.hub.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** 网关独立启动入口，负责 HTTP 路由和入口治理。 */
@SpringBootApplication
public class HubGatewayApplication {

    /**
     * 启动响应式网关，不在本进程加载业务服务实现。
     *
     * @param args 命令行配置参数。
     */
    public static void main(String[] args) {
        SpringApplication.run(HubGatewayApplication.class, args);
    }
}
