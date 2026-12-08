package com.hub.sdk.client;

import lombok.Getter;

/** 平台错误的安全投影，异常不会携带请求头、凭证或原始响应。 */
@Getter
public final class HubClientException extends RuntimeException {

    /** 远程 HTTP 状态；本地传输失败为零。 */
    private final int status;

    /** 稳定平台或客户端错误码。 */
    private final String code;

    /** 平台安全请求标识。 */
    private final String requestId;

    /**
     * 构造仅带安全诊断的 SDK 错误。
     *
     * @param status HTTP 状态。
     * @param code 稳定错误码。
     * @param requestId 远程请求标识。
     * @param message 固定文案。
     */
    HubClientException(int status, String code, String requestId, String message) {
        super(message);
        this.status = status;
        this.code = code;
        this.requestId = requestId;
    }
}
