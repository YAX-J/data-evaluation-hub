package com.hub.controlplane.entity.project;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 配额聚合查询专用投影，不映射新的物理表。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuotaUsageProjection {

    /** 存储上限。 */
    private long storageLimitBytes;

    /** 累计存储用量。 */
    private long storageUsedBytes;

    /** 未结算存储。 */
    private long reservedStorage;

    /** 月度 Token 上限。 */
    private long monthlyTokenLimit;

    /** 本月真实 Token 用量。 */
    private long usedTokens;

    /** 全部未结算 Token。 */
    private long reservedTokens;

    /** 当前查询绑定的 UTC 月。 */
    private String month;
}
