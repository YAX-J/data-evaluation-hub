package com.hub.infra.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** 服务间授权的强类型配置，未配置密钥或服务标识时业务访问拒绝放行。 */
@Data
@ConfigurationProperties("hub.authorization")
public class AuthorizationProperties {

    /** 当前服务对控制面声明的调用方标识，必须与控制面允许列表一致。 */
    private String serviceId;

    /** 至少三十二位的受控服务密钥，不进入日志。 */
    @ToString.Exclude
    private String internalToken;

    /** 本服务入站接受的轮换候选，不影响向控制面的出站密钥。 */
    @ToString.Exclude
    private List<String> internalTokens = List.of();

    /**
     * 对全部有效候选核对入站凭证，保留单密钥部署兼容性。
     *
     * @param token 来自内部调用的凭证。
     * @throws ResponseStatusException 未配置时返回 503，凭证不匹配时返回 403。
     */
    public void requireInternalToken(String token) {
        var candidates = Stream.concat(Stream.of(internalToken), Stream.ofNullable(internalTokens).flatMap(List::stream))
                .filter(Objects::nonNull)
                .filter(candidate -> candidate.length() >= 32)
                .toList();
        if (candidates.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }

        var actual = Objects.requireNonNullElse(token, "").getBytes(StandardCharsets.UTF_8);
        boolean matched = false;
        for (var candidate : candidates) {
            matched |= MessageDigest.isEqual(candidate.getBytes(StandardCharsets.UTF_8), actual);
        }
        if (!matched) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }
}
