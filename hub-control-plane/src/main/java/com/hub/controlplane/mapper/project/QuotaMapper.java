package com.hub.controlplane.mapper.project;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.controlplane.entity.project.CompletedTaskQuotaProjection;
import com.hub.controlplane.entity.project.QuotaReservationEntity;
import com.hub.controlplane.entity.project.QuotaUsageProjection;
import java.util.Optional;
import org.apache.ibatis.annotations.Param;

/** QuotaMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface QuotaMapper extends BaseMapper<QuotaReservationEntity> {

    /**
     * 读取当前项目已终态任务绑定的结算用量。
     *
     * @param projectId 项目隔离标识。
     * @param taskId 当前项目真实任务标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<CompletedTaskQuotaProjection> completedTask(
            @Param("projectId") String projectId,
            @Param("taskId") String taskId);

    /**
     * 聚合本项目当前月真实用量与未结算预占。
     *
     * @param projectId 项目隔离标识。
     * @param month UTC 自然月。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    QuotaUsageProjection usage(@Param("projectId") String projectId, @Param("month") String month);

    /**
     * 更新当前项目的预算上限。
     *
     * @param projectId 项目隔离标识。
     * @param storage 实际或预算存储字节。
     * @param tokens 实际或预算 Token。
     * @return 受影响行数。
     */
    int limits(
            @Param("projectId") String projectId,
            @Param("storage") long storage,
            @Param("tokens") long tokens);

    /**
     * 读取本项目真实主体的既有幂等预占。
     *
     * @param projectId 项目隔离标识。
     * @param subjectId 真实主体标识。
     * @param key 幂等请求键。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<QuotaReservationEntity> findByKey(
            @Param("projectId") String projectId,
            @Param("subjectId") String subjectId,
            @Param("key") String key);

    /**
     * 锁定并读取单笔预占，调用方须先在同一事务中锁定项目。
     *
     * @param projectId 项目隔离标识。
     * @param reservationId 本项目预占标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<QuotaReservationEntity> find(
            @Param("projectId") String projectId,
            @Param("reservationId") String reservationId);

    /**
     * 一次请求写入预占并用实际插入的记录生成审计，缩短项目锁持有时间。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @param eventId 预占审计标识。
     * @return 追加审计的行数。
     */
    int insertWithAudit(
            @Param("projectId") String projectId,
            @Param("entity") QuotaReservationEntity entity,
            @Param("eventId") String eventId);

    /**
     * 只更新预占结算行，多表累计由业务事务编排。
     *
     * @param projectId 项目隔离标识。
     * @param reservationId 本项目预占标识。
     * @param storage 实际或预算存储字节。
     * @param tokens 实际或预算 Token。
     * @return 受影响行数。
     */
    int settle(
            @Param("projectId") String projectId,
            @Param("reservationId") String reservationId,
            @Param("storage") long storage,
            @Param("tokens") long tokens);

    /**
     * 按明确归属执行addStorageUsage数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param storage 实际或预算存储字节。
     * @return 受影响行数。
     */
    int addStorageUsage(@Param("projectId") String projectId, @Param("storage") long storage);

    /**
     * 保留按项目月份 UPSERT 累计，禁止应用层先查后写。
     *
     * @param projectId 项目隔离标识。
     * @param month UTC 自然月。
     * @param tokens 实际或预算 Token。
     * @return 受影响行数。
     */
    int addMonthlyUsage(
            @Param("projectId") String projectId,
            @Param("month") String month,
            @Param("tokens") long tokens);
}
