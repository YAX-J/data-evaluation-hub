package com.hub.pipeline.service.pipeline;

import com.hub.clients.controlplane.ControlPlaneClient;
import com.hub.core.dto.auth.AuthorizationRequest;
import com.hub.core.enums.ErrorCode;
import com.hub.core.enums.Permission;
import com.hub.core.exception.HubException;
import com.hub.pipeline.config.AuthorizationProperties;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 业务服务入口再次校验真实主体、项目和写请求 CSRF，不信任外部主体或角色头。 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class PipelineRequestAccess {

    /** 唯一跨服务授权客户端。 */
    private final ControlPlaneClient control;

    /** 受控服务身份配置。 */
    private final AuthorizationProperties properties;

    /**
     * 按当前请求显式核对项目读取或加工写入权限。
     *
     * @param projectId 项目。
     * @param write 是否为写入或执行。
     * @return 控制面验证的真实主体标识。
     */
    public String require(String projectId, boolean write) {
        var value =
                control.authorize(
                        token(),
                        cookie(),
                        csrf(),
                        new AuthorizationRequest(
                                projectId,
                                write ? Permission.PIPELINE_WRITE : Permission.PROJECT_READ,
                                write));

        if (value == null || value.getId() == null || value.getId().isBlank()) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "项目授权响应不完整");
        }

        return value.getId();
    }

    /**
     * 提取服务端受控身份，不读取请求传入的内部密钥。
     *
     * @return 服务密钥。
     */
    public String token() {
        return properties.getInternalToken();
    }

    /**
     * 仅在同步请求内转发用户会话，不持久化到任务或数据库。
     *
     * @return 原始会话 Cookie。
     */
    public String cookie() {
        return request().getHeader("Cookie");
    }

    /**
     * 仅在当前同步写请求内转发 CSRF。
     *
     * @return 原始防伪头。
     */
    public String csrf() {
        return request().getHeader("X-XSRF-TOKEN");
    }

    /**
     * 获取受 Servlet 管理的当前请求，后台 Worker 不可借此伪造用户身份。
     *
     * @return 当前请求。
     */
    private HttpServletRequest request() {
        if (!(RequestContextHolder.getRequestAttributes()
                instanceof ServletRequestAttributes attributes)) {
            throw new HubException(ErrorCode.UNAUTHENTICATED, "需要真实用户会话");
        }
        return attributes.getRequest();
    }
}
