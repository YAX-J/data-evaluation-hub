package com.hub.core.contract.registry;

import java.util.Collections;
import java.util.TreeSet;
import com.hub.core.enums.SutCapability;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Set;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.hub.core.enums.PluginCapability;
import com.hub.core.enums.PluginKind;
import com.hub.core.util.PayloadSnapshot;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.Objects;
import lombok.Builder;
import lombok.Data;

/** 部署插件的不可变元信息，集合防御性复制，不包含执行逻辑。 */
@Data
@JsonPropertyOrder(alphabetic = true)
public final class PluginDescriptor {

    /** 稳定运行时标识。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    private final String pluginId;

    /** 实现版本。 */
    @NotBlank
    @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._+-]{0,63}")
    private final String version;

    /** 展示名称。 */
    @NotBlank
    @Size(max = 100)
    private final String name;

    /** 功能说明。 */
    @NotNull
    @Size(max = 1000)
    private final String description;

    /** 业务类型。 */
    @NotNull
    private final PluginKind kind;

    /** 实际执行能力。 */
    @NotNull
    private final PluginCapability capability;

    /** 离线配置契约。 */
    @NotNull
    private final Map<String, Object> configSchema;

    /**
     * 建立不可变元信息。
     *
     * @param pluginId 稳定标识。
     * @param version 实现版本。
     * @param name 名称。
     * @param description 说明。
     * @param kind 类型。
     * @param capability 执行能力。
     * @param configSchema 配置契约。
     */
    public PluginDescriptor(String pluginId, String version, String name, String description, PluginKind kind,
            PluginCapability capability, Map<String, Object> configSchema) {
        this(pluginId, version, name, description, kind, capability, configSchema, Set.of());
    }

    /** 适配器提供或指标要求的推理能力。 */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    private final Set<SutCapability> sutCapabilities;

    /**
     * 建立不可变元信息。
     *
     * @param pluginId 稳定标识。
     * @param version 实现版本。
     * @param name 名称。
     * @param description 说明。
     * @param kind 类型。
     * @param capability 执行能力。
     * @param configSchema 配置契约。
     * @param sutCapabilities 推理能力集合，旧版本可缺省。
     */
    @JsonCreator
    @Builder
    public PluginDescriptor(
            @JsonProperty("pluginId") String pluginId,
            @JsonProperty("version") String version,
            @JsonProperty("name") String name,
            @JsonProperty("description") String description,
            @JsonProperty("kind") PluginKind kind,
            @JsonProperty("capability") PluginCapability capability,
            @JsonProperty("configSchema") Map<String, Object> configSchema,
            @JsonProperty("sutCapabilities") Set<SutCapability> sutCapabilities) {
        this.sutCapabilities = sutCapabilities == null ? Set.of()
                : Collections.unmodifiableSet(new TreeSet<>(sutCapabilities));
        if (pluginId == null
                || !pluginId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
                || version == null
                || !version.matches("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}")
                || name == null
                || name.isBlank()
                || name.length() > 100
                || description == null
                || description.length() > 1000) {
            throw new IllegalArgumentException("插件元信息字段不合法");
        }
        this.pluginId = pluginId;
        this.version = version;
        this.name = name;
        this.description = description;
        this.kind = Objects.requireNonNull(kind);
        this.capability = Objects.requireNonNull(capability);
        this.configSchema = PayloadSnapshot.snapshot(Objects.requireNonNull(configSchema));
    }
}
