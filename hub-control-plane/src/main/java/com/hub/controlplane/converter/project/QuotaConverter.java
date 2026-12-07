package com.hub.controlplane.converter.project;

import com.hub.controlplane.entity.project.CompletedTaskQuotaProjection;
import com.hub.controlplane.entity.project.QuotaReservationEntity;
import com.hub.controlplane.entity.project.QuotaUsageProjection;
import com.hub.core.bo.project.QuotaReservation;
import com.hub.core.bo.task.TaskQuotaUsage;
import com.hub.core.enums.Permission;
import com.hub.core.vo.project.QuotaVO;
import java.util.Optional;

/** 配额实体和聚合投影的转换，结算业务规则保留在服务层。 */
public final class QuotaConverter {

    /** 无状态转换器不允许实例化。 */
    private QuotaConverter() {}

    /**
     * 恢复内部预占载体。
     *
     * @param entity 预占实体。
     * @return 原有内部契约。
     */
    public static QuotaReservation reservation(QuotaReservationEntity entity) {
        return new QuotaReservation(
                entity.getId(),
                entity.getProjectId(),
                entity.getSubjectId(),
                entity.getRequestKey(),
                entity.getStorageBytes(),
                entity.getTokens(),
                entity.getMonth(),
                Permission.valueOf(entity.getPermission()),
                entity.isSettled(),
                entity.getActualStorageBytes(),
                entity.getActualTokens());
    }

    /**
     * 保留不存在的预占语义。
     *
     * @param entity 查询结果。
     * @return 内部预占或空。
     */
    public static Optional<QuotaReservation> reservation(Optional<QuotaReservationEntity> entity) {
        return entity.map(QuotaConverter::reservation);
    }

    /**
     * 准备已授权的预算实体。
     *
     * @param value 内部预算。
     * @return 数据库实体。
     */
    public static QuotaReservationEntity entity(QuotaReservation value) {
        return new QuotaReservationEntity(
                value.getId(),
                value.getProjectId(),
                value.getSubjectId(),
                value.getRequestKey(),
                value.getStorageBytes(),
                value.getTokens(),
                value.getMonth(),
                value.getPermission().name(),
                value.isSettled(),
                value.getActualStorageBytes(),
                value.getActualTokens());
    }

    /**
     * 将聚合结果转换为原有配额响应。
     *
     * @param entity 数据库聚合投影。
     * @return 配额响应。
     */
    public static QuotaVO usage(QuotaUsageProjection entity) {
        return new QuotaVO(
                entity.getStorageLimitBytes(),
                entity.getStorageUsedBytes(),
                entity.getReservedStorage(),
                entity.getMonthlyTokenLimit(),
                entity.getUsedTokens(),
                entity.getReservedTokens(),
                entity.getMonth());
    }

    /**
     * 转换真实终态任务的结算来源。
     *
     * @param entity 数据库结果。
     * @return 结算载体或空。
     */
    public static Optional<TaskQuotaUsage> completed(
            Optional<CompletedTaskQuotaProjection> entity) {
        return entity.map(
                row ->
                        new TaskQuotaUsage(
                                row.getReservationId(),
                                row.getSubjectId(),
                                row.getStorageBytes(),
                                row.getTokens()));
    }

    /**
     * 还原聚合投影，保持测试和适配边界的字段含义一致。
     *
     * @param value 既有配额视图。
     * @return 对应数据库投影。
     */
    public static QuotaUsageProjection entity(QuotaVO value) {
        return new QuotaUsageProjection(
                value.getStorageLimitBytes(),
                value.getStorageUsedBytes(),
                value.getStorageReservedBytes(),
                value.getMonthlyTokenLimit(),
                value.getMonthlyTokensUsed(),
                value.getMonthlyTokensReserved(),
                value.getMonth());
    }
}
