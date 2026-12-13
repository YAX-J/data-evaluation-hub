package com.hub.controlplane.config;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 启用持久化任务的真实轮询和受应用生命周期管理的虚拟线程执行器。 */
@Configuration(proxyBeanMethods = false)
@Profile("middleware")
@EnableScheduling
@EnableConfigurationProperties({TaskExecutionProperties.class, LeakageProperties.class, OperationsProperties.class})
public class TaskExecutionConfiguration {

    /**
     * 创建真实导入执行器，Worker 自身限制每实例同时一个导入。
     *
     * @return 随容器关闭的虚拟线程执行器。
     */
    @Bean(destroyMethod = "close")
    public ExecutorService datasetImportExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
