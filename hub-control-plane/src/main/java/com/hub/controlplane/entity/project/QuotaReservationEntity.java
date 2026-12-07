package com.hub.controlplane.entity.project;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 项目配额预占数据库实体。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName(value = "quota_reservations", autoResultMap = true)
public class QuotaReservationEntity {

    /** 业务生成的预占标识。 */
    @TableId(value = "reservation_id", type = IdType.INPUT)
    private String id;

    /** 所属项目。 */
    private String projectId;

    /** 申请主体。 */
    private String subjectId;

    /** 主体作用域幂等键。 */
    private String requestKey;

    /** 存储预算上界。 */
    private long storageBytes;

    /** Token 预算上界。 */
    private long tokens;

    /** 预算月份。 */
    private String month;

    /** 执行所需权限名称。 */
    private String permission;

    /** 是否已结算。 */
    private boolean settled;

    /** 实际存储，未结算为空。 */
    private Long actualStorageBytes;

    /** 实际 Token，未结算为空。 */
    private Long actualTokens;
}
