package com.hub.controlplane.service.auth;

import com.hub.core.bo.auth.UserAccount;
import com.hub.core.dto.auth.CreateUserRequest;
import com.hub.core.dto.auth.LoginRequest;
import com.hub.core.dto.auth.RegistrationInviteRequest;
import com.hub.core.dto.auth.RegisterRequest;
import com.hub.core.vo.auth.SessionVO;
import com.hub.core.vo.auth.RegistrationInviteVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/** 真实账号认证及组织账号管理，不接受外部身份或角色声明。 */
public interface AccountService {

    /**
     * 校验真实账号密码，错误账号与错误密码使用相同错误响应。
     *
     * @param request 登录请求。
     * @return 已认证账号。
     */
    UserAccount authenticate(@NotNull @Valid LoginRequest request);

    /**
     * 读取当前会话对应的有效账号。
     *
     * @return 真实启用账号。
     */
    UserAccount current();

    /**
     * 创建普通组织账号，仅组织管理员可操作。
     *
     * @param request 真实账号资料。
     * @return 不包含密码的账号视图。
     */
    SessionVO create(@NotNull @Valid CreateUserRequest request);

    /**
     * 在部署允许时自助创建普通账号。
     *
     * @param request 自助注册资料。
     * @return 不包含密码的账号视图。
     */
    SessionVO register(@NotNull @Valid RegisterRequest request);

    /**
     * 为管理员已核对的邮箱签发一次性注册邀请。
     *
     * @param request 邀请邮箱。
     * @return 邀请凭证和过期时间。
     */
    RegistrationInviteVO issueRegistrationInvite(@NotNull @Valid RegistrationInviteRequest request);

    /** 空库首次初始化管理员，已有账号时不覆盖密码或权限。 */
    void bootstrap();

    /**
     * 将账号转换为不含凭证的会话视图。
     *
     * @param account 有效账号。
     * @return 组织级权限视图。
     */
    SessionVO view(UserAccount account);
}
