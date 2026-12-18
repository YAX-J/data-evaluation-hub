package com.hub.core.vo.sut;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.dto.sut.SutRegistrationRequest;
import com.hub.core.util.ContractChecks;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.Objects;
import lombok.Builder;
import lombok.Data;

/**
 * 经过安全校验后生成的开源 Agent 沙箱运行清单、本机启动命令与 SUT 登记预设。
 */
@Data
public final class AgentSandboxPlanVO {

    /** 标准化 hub-agent-sandbox.yaml 清单内容。 */
    @NotBlank
    private final String manifestYaml;

    /** 本机隔离沙箱一键启动命令。 */
    @NotBlank
    private final String launchCommand;

    /** 评测服务放行本机回环沙箱原点的配置项。 */
    @NotBlank
    private final String privateOriginFlag;

    /** 绑定固定 Commit SHA 与 Token 用量映射的 agent-trace SUT 注册请求预设。 */
    @NotNull
    private final SutRegistrationRequest sutRegistration;

    /**
     * 构建不可变的开源 Agent 沙箱运行规划快照。
     *
     * @param manifestYaml 标准化清单 YAML 文本。
     * @param launchCommand 本机隔离启动命令。
     * @param privateOriginFlag 本机回环白名单环境变量提示。
     * @param sutRegistration 被测对象注册请求预设。
     */
    @Builder
    @JsonCreator
    public AgentSandboxPlanVO(
            @JsonProperty("manifestYaml") String manifestYaml,
            @JsonProperty("launchCommand") String launchCommand,
            @JsonProperty("privateOriginFlag") String privateOriginFlag,
            @JsonProperty("sutRegistration") SutRegistrationRequest sutRegistration) {
        this.manifestYaml = ContractChecks.text(manifestYaml, "manifestYaml");
        this.launchCommand = ContractChecks.text(launchCommand, "launchCommand");
        this.privateOriginFlag = ContractChecks.text(privateOriginFlag, "privateOriginFlag");
        this.sutRegistration = Objects.requireNonNull(sutRegistration, "sutRegistration 不能为空");
    }
}
