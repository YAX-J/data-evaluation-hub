package com.hub.core.bo.credential;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** 仅供持久化使用的加密载荷。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EncryptedSecret {

    /** 主密钥标识。 */
    @JsonIgnore
    private String keyId;

    /** 独立随机初始化向量。 */
    @ToString.Exclude
    @JsonIgnore
    private byte[] iv;

    /** 包含认证标签的密文。 */
    @ToString.Exclude
    @JsonIgnore
    private byte[] ciphertext;
}
