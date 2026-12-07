package com.hub.pipeline.config;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

/** 仅在真实中间件模式启动流水线调度与受生命周期管理的虚拟线程。 */
@Configuration(proxyBeanMethods = false)
@Profile("middleware")
@EnableScheduling
@EnableConfigurationProperties(PipelineExecutionProperties.class)
public class PipelineExecutionConfiguration {

    /**
     * 创建工作线程，Worker 自身限制每实例只执行一个真实运行。
     *
     * @return 容器关闭时自动释放的执行器。
     */
    @Bean(destroyMethod = "close")
    @Primary
    public ExecutorService pipelineExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    /**
     * 通过独立调度线程续租，避免慢算子占用调度线程导致租约过期。
     *
     * @return 心跳调度器。
     */
    @Bean(destroyMethod = "shutdown")
    public ScheduledExecutorService pipelineHeartbeatScheduler() {
        return Executors.newScheduledThreadPool(
                2, Thread.ofVirtual().name("pipeline-heartbeat-", 0).factory());
    }
}
