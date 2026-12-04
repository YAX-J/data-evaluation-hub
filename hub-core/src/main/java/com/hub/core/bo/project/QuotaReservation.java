package com.hub.core.bo.project;

import com.hub.core.enums.Permission;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 控制面持久化的幂等资源预占。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class QuotaReservation {

    /** 预占标识。 */
    private String id;

    /** 项目标识。 */
    private String projectId;

    /** 提交主体。 */
    private String subjectId;

    /** 请求键。 */
    private String requestKey;

    /** 存储预占。 */
    private long storageBytes;

    /** Token 预占。 */
    private long tokens;

    /** 归属 UTC 月。 */
    private String month;

    /** 申请权限。 */
    private Permission permission;

    /** 是否已结算。 */
    private boolean settled;

    /** 结算存储字节。 */
    private Long actualStorageBytes;

    /** 结算 Token 数。 */
    private Long actualTokens;
}
