package com.hub.controlplane.service.auth;

import com.hub.controlplane.config.GovernanceProperties;
import com.hub.core.enums.ErrorCode;
import com.hub.core.exception.HubException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * 按调用方校验内部服务凭证，并对控制器声明的范围执行最小权限判断。
 *
 * <p>不存在任何共享单密钥回退：调用方未配置密钥或配置全部过短时失败关闭为 503，
 * 未知调用方、缺失或错误凭证、越权范围均返回 403。所有密钥比较使用
 * {@link MessageDigest#isEqual(byte[], byte[])}，且对轮换窗口内每个候选都执行比较。
 */
@Service
@Profile("middleware")
@RequiredArgsConstructor
public class InternalServiceGuard {

    /** 部署密钥的最小有效长度，过短配置视为未配置。 */
    private static final int MINIMUM_SECRET_LENGTH = 32;

    /** 从部署环境注入的按调用方密钥配置。 */
    private final GovernanceProperties properties;

    /**
     * 校验已知调用方及其凭证，返回解析后的调用方标识。
     *
     * @param callerId {@code X-Hub-Service} 请求头中的调用方标识。
     * @param actualToken {@code X-Hub-Service-Token} 请求头中的凭证。
     * @return 已完成凭证校验的调用方。
     * @throws HubException 未知调用方、凭证不匹配返回 403；未配置有效密钥返回 503。
     */
    public InternalCaller require(String callerId, String actualToken) {
        var caller =
                InternalCaller.from(callerId)
                        .orElseThrow(() -> new HubException(ErrorCode.FORBIDDEN, "内部服务身份无效"));
        List<String> configured = candidates(caller);

        if (configured.isEmpty()) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "内部服务授权尚未配置");
        }
        if (actualToken == null) {
            throw new HubException(ErrorCode.FORBIDDEN, "内部服务身份无效");
        }

        byte[] actual = actualToken.getBytes(StandardCharsets.UTF_8);
        boolean matched = false;
        for (String expected : configured) {
            // 轮换窗口内逐个比较，不因命中提前返回，避免通过耗时推断命中的密钥位置。
            matched |= MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8), actual);
        }
        if (!matched) {
            throw new HubException(ErrorCode.FORBIDDEN, "内部服务身份无效");
        }

        return caller;
    }

    /**
     * 在凭证校验之后执行范围检查，拒绝持有合法密钥但越界的调用方。
     *
     * @param scope 当前内部接口声明的范围。
     * @param callerId {@code X-Hub-Service} 请求头中的调用方标识。
     * @param actualToken {@code X-Hub-Service-Token} 请求头中的凭证。
     * @return 已完成凭证与范围校验的调用方。
     * @throws HubException 调用方越权返回 403，其余失败语义同 {@link #require(String, String)}。
     */
    public InternalCaller require(
            InternalScope scope,
            String callerId,
            String actualToken) {
        InternalCaller caller = require(callerId, actualToken);

        if (!scope.allows(caller)) {
            throw new HubException(ErrorCode.FORBIDDEN, "内部服务无权调用该接口");
        }

        return caller;
    }

    /**
     * 读取目标服务的有效轮换候选，保留部署的优先顺序。
     *
     * @param caller 目标调用方。
     * @return 有效密钥的只读列表。
     */
    public List<String> candidates(InternalCaller caller) {
        var configured = validTokens(caller);
        var other = caller == InternalCaller.PIPELINE ? InternalCaller.EVAL_ENGINE : InternalCaller.PIPELINE;
        if (validTokens(other).stream().anyMatch(configured::contains)) {
            throw new HubException(ErrorCode.SERVICE_UNAVAILABLE, "不同执行服务不可复用内部授权密钥");
        }
        return configured;
    }

    /**
     * 过滤无效候选，保留轮换顺序并去除同一服务的重复配置。
     *
     * @param caller 服务身份。
     * @return 有效候选列表。
     */
    private List<String> validTokens(InternalCaller caller) {
        return properties.configuredTokens(caller.getServiceId()).stream()
                .filter(value -> value != null && value.length() >= MINIMUM_SECRET_LENGTH)
                .distinct()
                .toList();
    }
}
