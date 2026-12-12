package com.hub.controlplane.mapper.auth;

import java.time.OffsetDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

/** 持久化邮箱绑定的注册凭证，签发时仅写入摘要。 */
public interface RegistrationInviteMapper {

    /**
     * 写入一次性邀请。
     *
     * @param hash 凭证摘要。
     * @param email 规范化邮箱。
     * @param subject 管理员主体。
     * @param expiresAt 过期时间。
     */
    @Insert("""
            INSERT INTO registration_invites (code_hash, email, issued_by, expires_at)
            VALUES (#{hash}, #{email}, #{subject}, #{expiresAt})
            """)
    void issue(@Param("hash") String hash, @Param("email") String email,
            @Param("subject") String subject, @Param("expiresAt") OffsetDateTime expiresAt);

    /**
     * 仅兑换尚未使用、未过期且邮箱匹配的邀请。
     *
     * @param hash 凭证摘要。
     * @param email 规范化邮箱。
     * @return 实际消耗的行数。
     */
    @Update("""
            UPDATE registration_invites SET consumed_at = now()
            WHERE code_hash = #{hash} AND email = #{email} AND consumed_at IS NULL AND expires_at > now()
            """)
    int consume(@Param("hash") String hash, @Param("email") String email);
}
