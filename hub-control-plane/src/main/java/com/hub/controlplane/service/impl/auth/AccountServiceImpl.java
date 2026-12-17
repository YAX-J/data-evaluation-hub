package com.hub.controlplane.service.impl.auth;

import com.hub.controlplane.config.GovernanceProperties;
import com.hub.controlplane.converter.auth.UserAccountConverter;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.controlplane.mapper.auth.RegistrationInviteMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.core.bo.auth.UserAccount;
import com.hub.core.dto.auth.CreateUserRequest;
import com.hub.core.dto.auth.LoginRequest;
import com.hub.core.dto.auth.RegistrationInviteRequest;
import com.hub.core.dto.auth.RegisterRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.auth.SessionVO;
import com.hub.core.vo.auth.RegistrationInviteVO;
import jakarta.validation.Validation;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/** 控制面的账号业务；数据库仅保存带随机盐的 BCrypt 哈希。 */
@Service
@Profile("middleware")
@Validated
@RequiredArgsConstructor
public class AccountServiceImpl implements AccountService {

    /** 固定合法哈希用于未知账号的耗时均衡，内容不是登录凭证。 */
    private static final String DUMMY =
            "$2a$12$R9h/cIPz0gi.URNNX3kh2OPST9/PgBkqquzi.Ss7KIUgO2t0jWMUW";

    /** 邀请凭证使用密码学随机源。 */
    private static final SecureRandom INVITE_RANDOM = new SecureRandom();

    /** 账号持久化访问。 */
    private final UserAccountMapper accounts;

    /** 邮箱邀请的签发与原子消费。 */
    private final RegistrationInviteMapper invites;

    /** 受控安全配置。 */
    private final GovernanceProperties properties;

    /** 标准密码编码器。 */
    private final PasswordEncoder encoder;

    /** {@inheritDoc} */
    @Override
    public UserAccount authenticate(LoginRequest request) {
        var account =
                UserAccountConverter.account(accounts.findByLogin(request.getUsername().trim()));
        boolean matched =
                encoder.matches(
                        request.getPassword(),
                        account.map(UserAccount::getPasswordHash).orElse(DUMMY));

        if (!matched || account.isEmpty() || !account.get().isEnabled()) {
            throw new HubException(ErrorCode.UNAUTHENTICATED, "账号或密码不正确");
        }

        return account.get();
    }

    /** {@inheritDoc} */
    @Override
    public UserAccount current() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();

        if (authentication == null
                || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof String id)
                || id.equals("anonymousUser")) {
            throw new HubException(ErrorCode.UNAUTHENTICATED, "请先登录");
        }

        return UserAccountConverter.account(accounts.findById(id))
                .filter(UserAccount::isEnabled)
                .orElseThrow(() -> new HubException(ErrorCode.UNAUTHENTICATED, "会话已失效"));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public SessionVO create(CreateUserRequest request) {
        if (!current().isPlatformAdmin()) {
            throw new HubException(ErrorCode.FORBIDDEN, "没有组织账号管理权限");
        }
        accounts.lockAccounts();

        return view(insert(request, false));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public SessionVO register(RegisterRequest request) {
        if (!properties.isSelfRegistrationEnabled()) {
            throw new HubException(ErrorCode.FORBIDDEN, "当前部署未开放自助注册");
        }
        var email = request.getEmail().trim().toLowerCase(Locale.ROOT);
        if (invites.consume(inviteHash(request.getInvitationCode()), email) != 1) {
            throw new HubException(ErrorCode.FORBIDDEN, "邀请码无效、已使用、已过期或与邮箱不匹配");
        }
        accounts.lockAccounts();

        var username = request.getUsername().trim().toLowerCase(Locale.ROOT);
        var legacy = UserAccountConverter.account(accounts.findByLogin(username));
        if (legacy.isPresent()) {
            var owner = legacy.get();
            // 历史账号须同时证明原密码和受邀邮箱，不改动已有账号或会话身份。
            if (owner.isEnabled() && username.equalsIgnoreCase(owner.getUsername())
                    && email.equalsIgnoreCase(owner.getEmail())
                    && request.getPassword().getBytes(StandardCharsets.UTF_8).length <= 72
                    && encoder.matches(request.getPassword(), owner.getPasswordHash())
                    && accounts.confirmIdentity(owner.getId()) == 1) {
                return view(owner);
            }
            throw new HubException(ErrorCode.CONFLICT, "登录名或邮箱已存在");
        }

        var ordinary = CreateUserRequest.builder()
                .username(request.getUsername())
                .name(request.getName())
                .email(request.getEmail())
                .password(request.getPassword())
                .build();

        return view(insert(ordinary, false));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public RegistrationInviteVO issueRegistrationInvite(RegistrationInviteRequest request) {
        var admin = current();
        if (!properties.isSelfRegistrationEnabled()) {
            throw new HubException(ErrorCode.FORBIDDEN, "当前部署未开放自助注册");
        }
        if (!admin.isPlatformAdmin()) {
            throw new HubException(ErrorCode.FORBIDDEN, "当前账号不能签发注册邀请");
        }
        var email = request.getEmail().trim().toLowerCase(Locale.ROOT);
        byte[] random = new byte[32];
        INVITE_RANDOM.nextBytes(random);
        var code = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        var expiresAt = OffsetDateTime.now(ZoneOffset.UTC).plusHours(24);
        invites.issue(inviteHash(code), email, admin.getId(), expiresAt);

        return new RegistrationInviteVO(email, code, expiresAt);
    }

    /**
     * 将一次性明文凭证转换为可持久化的摘要。
     *
     * @param code 一次性凭证。
     * @return SHA-256 小写十六进制摘要。
     */
    private String inviteHash(String code) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("当前运行时缺少 SHA-256", exception);
        }
    }

    /** {@inheritDoc} */
    @Override
    @Transactional
    public void bootstrap() {
        if (!properties.isBootstrapEnabled()) {
            return;
        }
        accounts.lockAccounts();

        if (accounts.count() != 0) {
            return;
        }

        var request =
                new CreateUserRequest(
                        properties.getBootstrapUsername(),
                        properties.getBootstrapName(),
                        properties.getBootstrapEmail(),
                        properties.getBootstrapPassword(),
                        true);

        // 配置入口不通过 HTTP 校验器，使用相同的字段约束，拒绝默认或不完整管理员。
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            if (!factory.getValidator().validate(request).isEmpty()) {
                throw new IllegalStateException("首次管理员配置不完整或密码不满足要求");
            }
        }
        insert(request, true);
    }

    /**
     * 在已串行化的事务内创建账号，避免用户名和邮箱交叉命名导致登录歧义。
     *
     * @param request 账号资料。
     * @param admin 是否为首次组织管理员。
     * @return 已持久化账号。
     */
    private UserAccount insert(CreateUserRequest request, boolean admin) {
        var username = request.getUsername().trim().toLowerCase(Locale.ROOT);
        var email = request.getEmail().trim().toLowerCase(Locale.ROOT);

        if (UserAccountConverter.account(accounts.findByLogin(username)).isPresent()
                || UserAccountConverter.account(accounts.findByLogin(email)).isPresent()) {
            throw new HubException(ErrorCode.CONFLICT, "登录名或邮箱已存在");
        }
        if (request.getPassword().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new HubException(ErrorCode.INVALID_ARGUMENT, "密码的 UTF-8 编码长度不能超过 72 字节");
        }

        var account =
                new UserAccount(
                        UUID.randomUUID().toString(),
                        username,
                        request.getName().trim(),
                        email,
                        encoder.encode(request.getPassword()),
                        true,
                        admin,
                        admin || request.isProjectCreator());
        accounts.insert(UserAccountConverter.entity(account));

        return account;
    }

    /** {@inheritDoc} */
    @Override
    public SessionVO view(UserAccount account) {
        var permissions = new ArrayList<Permission>();

        if (account.isProjectCreator()) {
            permissions.add(Permission.PROJECT_CREATE);
        }
        if (account.isPlatformAdmin()) {
            permissions.add(Permission.USER_MANAGE);
        }

        return new SessionVO(
                account.getId(), account.getName(), account.getEmail(), List.copyOf(permissions));
    }
}
