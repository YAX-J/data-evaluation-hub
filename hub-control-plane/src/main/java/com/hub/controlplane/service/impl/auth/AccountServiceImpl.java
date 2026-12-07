package com.hub.controlplane.service.impl.auth;

import com.hub.controlplane.config.GovernanceProperties;
import com.hub.controlplane.converter.auth.UserAccountConverter;
import com.hub.controlplane.mapper.auth.UserAccountMapper;
import com.hub.controlplane.service.auth.AccountService;
import com.hub.core.bo.auth.UserAccount;
import com.hub.core.dto.auth.CreateUserRequest;
import com.hub.core.dto.auth.LoginRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.core.vo.auth.SessionVO;
import jakarta.validation.Validation;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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

    /** 账号持久化访问。 */
    private final UserAccountMapper accounts;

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
