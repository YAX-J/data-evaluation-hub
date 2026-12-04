package com.hub.controlplane.database;

import org.springframework.boot.SpringApplication;

/** 隔离浏览器验收入口：复用真实治理组件和 Feign，不装配测试类的 Mockito 替身。 仅在 test classpath 中提供，启动时必须显式指定专用数据库、测试账号和主密钥。 */
public final class RegistryBrowserApplication {

    /** 工具入口不可实例化。 */
    private RegistryBrowserApplication() {}

    /**
     * 启动真实 HTTP 与数据库业务，执行服务地址由参数指定。
     *
     * @param args 仅测试部署配置。
     */
    public static void main(String[] args) {
        SpringApplication.run(GovernanceHttpIT.TestApplication.class, args);
    }
}
