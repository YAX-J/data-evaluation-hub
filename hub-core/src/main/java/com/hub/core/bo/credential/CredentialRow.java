package com.hub.core.bo.credential;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hub.core.vo.credential.CredentialVO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 控制面内部密文行，不可作为 HTTP 响应。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CredentialRow {

    /** 安全元数据。 */
    private CredentialVO metadata;

    /** 不可输出的加密载荷。 */
    @ToString.Exclude
    @JsonIgnore
    private EncryptedSecret encrypted;
}
