package com.hub.eval.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** 避免长时间执行的推理领取任务阻塞父评测恢复与报告索引。 */
@Configuration(proxyBeanMethods = false)
@Profile("middleware")
public class EvaluationSchedulingConfiguration {

    /**
     * 为推理领取与父评测核对提供独立的固定延时执行槽位。
     *
     * @return 由 Spring 管理生命周期的调度器。
     */
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("hub-eval-scheduled-");
        return scheduler;
    }
}
