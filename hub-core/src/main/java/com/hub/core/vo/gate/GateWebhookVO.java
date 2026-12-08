package com.hub.core.vo.gate;

import lombok.AllArgsConstructor;
import lombok.Data;

/** CI Webhook 返回可用于流水线判定和回写的摘要。 */
@Data
@AllArgsConstructor
public class GateWebhookVO {

    /** 已持久化的门禁判定。 */
    private final GateAuditVO execution;

    /** 可显示的 Markdown 摘要。 */
    private final String markdown;

    /** 已成功写到部署配置的目标。 */
    private final boolean published;
}
