package com.hub.controlplane.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 控制面内置 Worker 的有界执行参数。 */
@Data
@Validated
@ConfigurationProperties("hub.tasks")
public class TaskExecutionProperties {

    /** 是否启用真实导入 Worker，隔离测试可关闭自动领取。 */
    private boolean workerEnabled = true;

    /** 领取轮询间隔，单位毫秒。 */
    @Min(100)
    private long pollDelayMillis = 1000;

    /** 当前领取的有效秒数，必须周期心跳续期。 */
    @Min(15)
    @Max(3600)
    private long leaseSeconds = 60;
}
