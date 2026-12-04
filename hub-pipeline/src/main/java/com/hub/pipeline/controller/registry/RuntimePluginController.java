package com.hub.pipeline.controller.registry;

import com.hub.core.contract.registry.PluginDescriptor;
import com.hub.pipeline.config.AuthorizationProperties;
import com.hub.pipeline.service.registry.RuntimePluginCatalog;
import io.swagger.v3.oas.annotations.Hidden;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** 仅供受信控制面读取的实际插件目录，网关没有内部路由。 */
@RestController
@RequiredArgsConstructor
@Hidden
@RequestMapping("/internal/v1/plugins")
public class RuntimePluginController {

    /** 部署服务密钥。 */
    private final AuthorizationProperties properties;

    /** 已部署执行插件。 */
    private final RuntimePluginCatalog catalog;

    /**
     * 校验服务身份后返回目录，不接受外部用户身份头。
     *
     * @param token 受控服务密钥。
     * @return 实际目录。
     */
    @GetMapping
    public List<PluginDescriptor> list(
            @RequestHeader(value = "X-Hub-Service-Token", required = false) String token) {
        String expected = properties.getInternalToken();

        if (expected == null || expected.length() < 32) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (token == null
                || !MessageDigest.isEqual(
                        expected.getBytes(StandardCharsets.UTF_8),
                        token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }

        return catalog.list();
    }
}
