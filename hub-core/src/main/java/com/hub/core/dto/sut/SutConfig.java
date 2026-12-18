package com.hub.core.dto.sut;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.hub.core.util.ContractChecks;
import com.hub.core.util.PayloadSnapshot;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.util.Map;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;

/** 被测对象调用配置，固定项目和服务版本；只保存凭证引用，不保存明文密钥。 */
@Data
public final class SutConfig {

    /** 所属项目标识，归属和权限由业务服务校验。 */
    @NotBlank
    private final String projectId;

    /** 项目内目标登记 ID，仅供执行层限流，历史配置可省略。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final String targetId;

    /** 固定的被测对象版本，用于复现及缓存绑定。 */
    @NotBlank
    private final String sutVersion;

    /** 可选的调用地址；访问范围与凭证要求由适配器业务实现校验。 */
    @ToString.Exclude
    private final URI endpoint;

    /** 可选凭证引用，不保存明文密钥，也不写入默认字符串表示。 */
    @ToString.Exclude
    private final String credentialRef;

    /** 插件参数的不可变 JSON 快照，不写入默认字符串表示。 */
    @NotNull
    @ToString.Exclude
    private final Map<String, Object> parameters;

    /**
     * 构建被测对象调用配置，检查字段约束并保护不可变性。
     *
     * @param projectId 所属项目标识，归属和权限由业务服务校验。
     * @param sutVersion 固定的被测对象版本，用于复现及缓存绑定。
     * @param endpoint 可选的调用地址；访问范围与凭证要求由适配器业务实现校验。
     * @param credentialRef 可选凭证引用，不保存明文密钥，也不写入默认字符串表示。
     * @param parameters 插件参数 JSON 对象，构造时复制而不修改调用方集合。
     * @throws com.hub.core.exception.HubException 字段不满足构造约束时抛出。
     */
    public SutConfig(String projectId, String sutVersion, URI endpoint, String credentialRef,
            Map<String, Object> parameters) {
        this(projectId, sutVersion, endpoint, credentialRef, parameters, null);
    }

    /**
     * 恢复带登记标识的执行配置。
     *
     * @param projectId 项目。
     * @param sutVersion 目标版本。
     * @param endpoint 端点。
     * @param credentialRef 凭证引用。
     * @param parameters 配置参数。
     * @param targetId 目标登记标识。
     */
    @Builder
    @JsonCreator
    public SutConfig(
            @JsonProperty("projectId") String projectId,
            @JsonProperty("sutVersion") String sutVersion,
            @JsonProperty("endpoint") URI endpoint,
            @JsonProperty("credentialRef") String credentialRef,
            @JsonProperty("parameters") Map<String, Object> parameters,
            @JsonProperty("targetId") String targetId) {
        this.targetId = targetId;
        this.projectId = ContractChecks.text(projectId, "projectId");
        this.sutVersion = ContractChecks.text(sutVersion, "sutVersion");
        this.endpoint = endpoint;
        this.credentialRef =
                credentialRef == null ? null : ContractChecks.text(credentialRef, "credentialRef");
        this.parameters = PayloadSnapshot.snapshot(parameters);
    }
}
