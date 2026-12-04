package com.hub.controlplane.service.auth;

import com.hub.core.bo.auth.UserAccount;
import com.hub.core.dto.auth.CreateUserRequest;
import com.hub.core.dto.auth.LoginRequest;
import com.hub.core.vo.auth.SessionVO;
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
