package com.hub.core.vo.common;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 统一安全错误响应，不携带内部异常正文。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ApiErrorVO {

    /** 稳定错误码。 */
    private String code;

    /** 可安全展示的错误消息。 */
    private String message;

    /** 本次服务生成的请求标识。 */
    private String traceId;
}
