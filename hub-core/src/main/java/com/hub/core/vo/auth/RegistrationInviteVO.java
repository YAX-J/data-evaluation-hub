package com.hub.core.vo.auth;

import java.time.OffsetDateTime;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.ToString;

/** 仅在签发时返回的一次性注册邀请。 */
@Data
@AllArgsConstructor
public class RegistrationInviteVO {

    /** 绑定的收件邮箱。 */
    private String email;

    /** 由管理员通过可信渠道交给邮箱持有者的一次性凭证。 */
    @ToString.Exclude
    private String code;

    /** 服务端记录的过期时间。 */
    private OffsetDateTime expiresAt;
}
