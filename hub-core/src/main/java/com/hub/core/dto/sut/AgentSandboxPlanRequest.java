package com.hub.core.dto.sut;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 校验并生成开源 Agent 隔离沙箱运行清单与 SUT 预设配置请求。
 */
@Data
public class AgentSandboxPlanRequest {

    /** 被测 Agent 名称标识。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
    private String name;

    /** GitHub 或受控 Git 仓库地址。 */
    @NotBlank
    @Size(max = 512)
    private String repoUrl;

    /** 固定 40 位小写十六进制 Git 提交摘要。 */
    @NotBlank
    @Pattern(regexp = "[0-9a-f]{40}")
    private String commitSha;

    /** 容器内入口模式。 */
    @NotBlank
    @Pattern(regexp = "http|python-callable|cli")
    private String entryType = "python-callable";

    /** Python 模块函数路径（module:func）或受控启动命令。 */
    @NotBlank
    @Size(max = 512)
    private String entry;

    /** 宿主机回环映射端口。 */
    @Min(1024)
    @Max(65535)
    private int hostPort = 18090;

    /** 受控 LLM 代理转发的白名单上游模型端点。 */
    @NotBlank
    @Size(max = 512)
    private String upstreamUrl = "http://host.docker.internal:11434/v1";

    /** 允许沙箱调用的模型名称。 */
    @NotBlank
    @Size(max = 128)
    private String model;

    /** 单样本最大允许 LLM 调用轮次（防死循环熔断）。 */
    @Min(1)
    @Max(100)
    private int maxCallsPerSample = 15;

    /** 单样本最大允许总 Token 消耗。 */
    @Min(64)
    @Max(500000)
    private int maxTokensPerSample = 32000;

    /** 沙箱容器 CPU 核数配额。 */
    @DecimalMin("0.25")
    @DecimalMax("16.0")
    private double cpus = 2.0;

    /** 沙箱容器内存上限（MB）。 */
    @Min(256)
    @Max(16384)
    private int memoryMb = 2048;

    /** 单条样本执行超时秒数。 */
    @Min(1)
    @Max(600)
    private int sampleTimeoutSeconds = 120;

    /** 容器底层隔离运行时（default 或 gVisor runsc）。 */
    @NotBlank
    @Pattern(regexp = "default|runsc")
    private String ociRuntime = "default";
}
