package com.hub.core.bo.credential;
import lombok.*;
import jakarta.validation.constraints.*;
import com.hub.core.enums.*;
import java.util.*;
import java.time.*;

/** 控制面内部密文行，不可作为 HTTP 响应。 */
@Data @NoArgsConstructor @AllArgsConstructor @Builder
public class CredentialRow {
    /** 安全元数据。 */

    private com.hub.core.vo.credential.CredentialVO metadata;
    /** 不可输出的加密载荷。 */
    @ToString.Exclude @com.fasterxml.jackson.annotation.JsonIgnore
    private EncryptedSecret encrypted;
}
