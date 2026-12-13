package com.hub.controlplane.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 项目告警的初始阈值，由部署方按服务目标配置，达到阈值即触发。 */
@Data
@Validated
@ConfigurationProperties("hub.operations")
public class OperationsProperties {

    /** 排队最长等待时间阈值，单位秒。 */
    @Min(1)
    private long queueSeconds = 300;

    /** 端到端任务时长 P95 阈值，单位秒。 */
    @Min(1)
    private long durationSeconds = 3600;

    /** 开始计算失败率告警所需的最少终态任务数。 */
    @Min(1)
    private long minimumFinished = 10;

    /** 失败率百分比阈值。 */
    @Min(1)
    @Max(100)
    private int failurePercent = 10;

    /** 待投递修订数阈值。 */
    @Min(1)
    private long backlog = 100;
}
