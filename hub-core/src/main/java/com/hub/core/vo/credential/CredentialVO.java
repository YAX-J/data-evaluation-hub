package com.hub.core.vo.credential;

import com.hub.core.enums.CredentialKind;
import com.hub.core.enums.ManagedStatus;
import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 凭证元数据，固定掩码不反映秘密长度。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CredentialVO {

    /** 稳定引用。 */
    private String id;

    /** 名称。 */
    private String name;

    /** 说明。 */
    private String description;

    /** 类型。 */
    private CredentialKind kind;

    /** 状态。 */
    private ManagedStatus status;

    /** 修订号。 */
    private long revision;

    /** 固定掩码。 */
    private String mask;

    /** 创建时间。 */
    private OffsetDateTime createdAt;

    /** 修改时间。 */
    private OffsetDateTime updatedAt;
}
