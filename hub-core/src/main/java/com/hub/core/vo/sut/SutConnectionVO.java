package com.hub.core.vo.sut;

import lombok.AllArgsConstructor;
import lombok.Data;

/** 服务连接探测的安全结果，不包含传输或鉴权细节。 */
@Data
@AllArgsConstructor
public class SutConnectionVO {

    /** 是否完成 TCP 或 TLS 握手。 */
    private boolean reachable;

    /** 探测耗时，单位毫秒。 */
    private long latencyMs;

    /** 可展示的固定结果文案。 */
    private String message;
}
