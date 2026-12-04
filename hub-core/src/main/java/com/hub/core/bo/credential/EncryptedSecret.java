package com.hub.core.bo.credential;
import lombok.*;
import jakarta.validation.constraints.*;
import com.hub.core.enums.*;
import java.util.*;
import java.time.*;

/** 仅供持久化使用的加密载荷。 */
@Data @NoArgsConstructor @AllArgsConstructor @Builder
public class EncryptedSecret {
    /** 主密钥标识。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String keyId;
    /** 独立随机初始化向量。 */
    @ToString.Exclude @com.fasterxml.jackson.annotation.JsonIgnore
    private byte[] iv;
    /** 包含认证标签的密文。 */
    @ToString.Exclude @com.fasterxml.jackson.annotation.JsonIgnore
    private byte[] ciphertext;
}
