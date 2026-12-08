package com.hub.core.vo.sut;

import com.hub.core.enums.ManagedStatus;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.Map;
import lombok.Builder;
import lombok.Data;
import lombok.ToString;

/** 项目内登记的 SUT 版本，仅暴露调用配置和凭证引用。 */
@Data
@Builder
public class SutRegistrationVO {

    /** 版本登记标识。 */
    private String id;

    /** 被测对象名称。 */
    private String name;

    /** 固定版本。 */
    private String version;

    /** 运行时适配器。 */
    private String adapterId;

    /** 服务地址。 */
    @ToString.Exclude
    private URI endpoint;

    /** 凭证引用，无凭证时为空。 */
    @ToString.Exclude
    private String credentialRef;

    /** 非秘密运行配置。 */
    @ToString.Exclude
    private Map<String, Object> config;

    /** 登记可用性。 */
    private ManagedStatus status;

    /** 登记时间。 */
    private OffsetDateTime createdAt;
}
