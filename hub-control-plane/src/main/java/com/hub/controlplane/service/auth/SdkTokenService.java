package com.hub.controlplane.service.auth;

import com.hub.controlplane.config.GovernanceSecurityConfiguration;
import com.hub.controlplane.config.SdkTokenProperties;
import com.hub.controlplane.converter.auth.UserAccountConverter;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.core.bo.auth.UserAccount;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import com.hub.core.vo.auth.SessionVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.stereotype.Service;

/** 将部署授权的短期令牌交换为现有账号会话，权限仍由真实项目 RBAC 计算。 */
@Service
@Profile("middleware")
@EnableConfigurationProperties(SdkTokenProperties.class)
@RequiredArgsConstructor
public class SdkTokenService {

    /** 公共标识与至少三十二个字符的随机部分。 */
    private static final Pattern TOKEN = Pattern.compile("([A-Za-z0-9_-]{1,48})\\.[A-Za-z0-9_-]{32,160}");

    /** 独立受控配置。 */
    private final SdkTokenProperties properties;

    /** 真实账号。 */
    private final UserAccountMapper users;

    /** 复用账号视图和已启用账号的权限模型。 */
    private final AccountService accounts;

    /** 服务端 CSRF 会话轮换。 */
    private final SessionCsrfService csrf;

    /** 按来源与公开标识限制无效凭证的重试。 */
    private final LoginThrottleService throttle;

    /** 与其他控制面会话使用相同系统时间。 */
    private final Clock clock;

    /**
     * 校验部署授权并交换有效期内的服务器会话。
     *
     * @param authorization Bearer 令牌头。
     * @param request 原始请求及已建立的匿名 CSRF 会话。
     * @param response Cookie 下发响应。
     * @return 已认证账号视图。
     */
    public SessionVO exchange(
            String authorization, HttpServletRequest request, HttpServletResponse response) {
        String raw = authorization.startsWith("Bearer ") ? authorization.substring(7) : "";
        var token = TOKEN.matcher(raw);
        boolean validFormat = token.matches();
        String publicId = validFormat ? token.group(1) : "invalid";
        throttle.acquire("sdk-token:" + publicId, request.getRemoteAddr());

        var grant = validFormat ? properties.getTokens().get(publicId) : null;
        var now = clock.instant();
        if (grant == null || grant.getExpiresAt() == null || !grant.getExpiresAt().isAfter(now)
                || grant.getSubjectId() == null || !matches(raw, grant.getSha256())) {
            throw new HubException(ErrorCode.UNAUTHENTICATED, "SDK 令牌无效或已失效");
        }
        var user = UserAccountConverter.account(users.findById(grant.getSubjectId()))
                .filter(UserAccount::isEnabled)
                .orElseThrow(() -> new HubException(ErrorCode.UNAUTHENTICATED, "SDK 令牌无效或已失效"));
        var session = request.getSession(true);
        request.changeSessionId();
        session.setAttribute(GovernanceSecurityConfiguration.SUBJECT, user.getId());
        session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, user.getId());
        session.setAttribute(GovernanceSecurityConfiguration.SDK_SESSION_EXPIRY,
                Math.min(grant.getExpiresAt().getEpochSecond(), now.plus(Duration.ofMinutes(15)).getEpochSecond()));
        csrf.rotate(request, response);
        return accounts.view(user);
    }

    /**
     * 比较传入令牌与受控摘要，避免明文令牌进入配置及错误信息。
     *
     * @param raw 完整令牌。
     * @param configured 小写或大写十六进制摘要。
     * @return 是否匹配。
     */
    private boolean matches(String raw, String configured) {
        if (configured == null || !configured.matches("[A-Fa-f0-9]{64}")) {
            return false;
        }
        try {
            byte[] actual = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            return MessageDigest.isEqual(actual, HexFormat.of().parseHex(configured));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("运行时缺少 SHA-256", exception);
        }
    }
}
