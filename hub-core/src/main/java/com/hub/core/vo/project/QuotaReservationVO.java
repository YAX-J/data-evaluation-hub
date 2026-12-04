package com.hub.core.vo.project;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 幂等资源预占结果；任务仍由所属业务服务真实提交。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuotaReservationVO {

    /** 预占标识。 */
    private String id;

    /** 稳定请求键。 */
    private String requestKey;

    /** 预占存储字节数。 */
    private long storageBytes;

    /** 预占 Token 数。 */
    private long tokens;

    /** 预占归属的 UTC 月。 */
    private String month;

    /** 是否已结算。 */
    private boolean settled;
}
