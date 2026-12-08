package com.hub.controlplane.controller.registry;

import com.hub.controlplane.service.auth.InternalScope;
import com.hub.controlplane.service.auth.InternalServiceGuard;
import com.hub.controlplane.service.credential.CredentialService;
import com.hub.controlplane.service.registry.PluginService;
import com.hub.core.vo.credential.CredentialVO;
import com.hub.core.vo.registry.PluginVO;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 服务身份和原会话共同授权的只读引用校验，不提供明文取密。 */
@RestController
@Profile("middleware")
@RequiredArgsConstructor
@Hidden
@RequestMapping("/internal/v1/projects/{projectId}")
public class InternalReferenceController {

    /** 服务身份与调用方范围校验。 */
    private final InternalServiceGuard guard;

    /** 项目插件权限与运行时校验。 */
    private final PluginService plugins;

    /** 项目凭证权限及密文认证。 */
    private final CredentialService credentials;

    /**
     * 验证任务插件引用。
     *
     * @param caller 调用方服务标识。
     * @param token 服务密钥。
     * @param projectId 项目。
     * @param id 引用。
     * @return 安全元信息。
     */
    @GetMapping("/plugins/{id}/reference")
    public PluginVO plugin(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String id) {
        guard.require(InternalScope.REFERENCE, caller, token);
        return plugins.reference(projectId, id);
    }

    /**
     * 验证凭证引用，不返回秘密。
     *
     * @param caller 调用方服务标识。
     * @param token 服务密钥。
     * @param projectId 项目。
     * @param id 引用。
     * @return 固定掩码元数据。
     */
    @GetMapping("/credentials/{id}/reference")
    public CredentialVO credential(
            @RequestHeader(value = "X-Hub-Service", required = false) String caller,
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token,
            @PathVariable String projectId,
            @PathVariable String id) {
        guard.require(InternalScope.REFERENCE, caller, token);
        return credentials.validateReference(projectId, id);
    }
}
