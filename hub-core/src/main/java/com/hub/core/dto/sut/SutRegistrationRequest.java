package com.hub.core.dto.sut;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.Map;
import lombok.Data;
import lombok.ToString;

/** 登记一个不可原地修改的被测对象版本。 */
@Data
public class SutRegistrationRequest {

    /** 被测对象名称。 */
    @NotBlank
    @Size(max = 200)
    private String name;

    /** 固定被测版本。 */
    @NotBlank
    @Size(max = 128)
    @JsonAlias("sutVersion")
    private String version;

    /** 对应已部署适配器。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private String adapterId;

    /** 明确的服务连接地址。 */
    @NotNull
    @ToString.Exclude
    private URI endpoint;

    /** 本项目可选凭证引用。 */
    @Size(max = 128)
    @ToString.Exclude
    private String credentialRef;

    /** 按适配器配置约束提交的非秘密参数。 */
    @NotNull
    @ToString.Exclude
    private Map<String, Object> config;
}
