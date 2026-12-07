package com.hub.pipeline.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** 流水线本地执行器的服务端资源边界，提交者不能通过请求放宽。 */
@Data
@Validated
@ConfigurationProperties("hub.pipeline")
public class PipelineExecutionProperties {

    /** 服务端选择真实执行后端，未部署后端时失败关闭。 */
    @NotBlank
    private String executor = "local";

    /** 一次内存中的最大输入批次。 */
    @Min(1)
    @Max(1000)
    private int batchSize = 100;

    /** 单个节点的完整输出上界。 */
    @Min(1)
    @Max(10000000)
    private long maxRows = 1000000;

    /** 当前运行所有已提交节点分片的累计暂存上界。 */
    @Min(1048576)
    private long maxStageBytes = 1073741824;

    /** 独立于算子耗时的续租间隔。 */
    @Min(1)
    @Max(10)
    private int heartbeatSeconds = 5;
}
