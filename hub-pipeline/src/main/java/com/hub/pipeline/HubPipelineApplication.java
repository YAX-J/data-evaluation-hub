package com.hub.pipeline;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** hub-pipeline 服务的独立启动入口，仅扫描本服务的业务组件。 */
@SpringBootApplication
public class HubPipelineApplication {

    /**
     * 启动独立 HTTP 服务，通过配置选择本地直连或 Nacos 服务发现。
     *
     * @param args 命令行配置参数。
     */
    public static void main(String[] args) {
        SpringApplication.run(HubPipelineApplication.class, args);
    }
}
