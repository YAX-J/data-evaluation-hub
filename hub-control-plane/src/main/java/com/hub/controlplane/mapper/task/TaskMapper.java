package com.hub.controlplane.mapper.task;

import com.hub.core.bo.ProjectTaskMetrics;
import com.hub.core.vo.eval.EvalChildObservation;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.controlplane.entity.task.TaskEntity;
import com.hub.controlplane.entity.task.TaskTrendProjection;
import com.hub.core.enums.TaskType;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Param;

/** TaskMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface TaskMapper extends BaseMapper<TaskEntity> {

    /**
     * 查询同项目、指定父评测已经被控制面接收的推理任务。
     *
     * @param projectId 项目。
     * @param ids 冻结的父运行标识。
     * @return 最小恢复投影。
     */
    List<EvalChildObservation> evaluationChildren(@Param("projectId") String projectId, @Param("ids") List<String> ids);

    /**
     * 从显式项目范围筛选已成功的推理子任务。
     *
     * @param projectId 项目。
     * @param ids 候选子任务。
     * @return 已完成任务标识。
     */
    List<String> completedInferenceIds(@Param("projectId") String projectId, @Param("ids") List<String> ids);

    /**
     * 批量读取同项目的推理任务，结果可用于评测父运行聚合。
     *
     * @param projectId 已授权项目。
     * @param ids 非空的有界任务标识集合。
     * @return 所属项目中的真实推理任务。
     */
    List<TaskEntity> inferenceStates(@Param("projectId") String projectId, @Param("ids") List<String> ids);

    /**
     * 受控 Worker 查询至多十个尚未清理源对象的终态任务。
     *
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<TaskEntity> pendingSourceCleanup();

    /**
     * 按项目幂等记录精确源版本清理完成。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @return 受影响行数。
     */
    int sourceCleaned(@Param("projectId") String projectId, @Param("id") String id);

    /**
     * 按项目和预算绑定核对实际用量上界。
     *
     * @param projectId 项目隔离标识。
     * @param reservationId 本项目预占标识。
     * @param storage 实际或预算存储字节。
     * @param tokens 实际或预算 Token。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    boolean withinBudget(
            @Param("projectId") String projectId,
            @Param("reservationId") String reservationId,
            @Param("storage") long storage,
            @Param("tokens") long tokens);

    /**
     * 按项目和任务读取，保持先项目后任务的加锁次序。
     *
     * @param projectId 项目隔离标识。
     * @param id 资源标识。
     * @param lock 是否加事务行锁。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<TaskEntity> find(
            @Param("projectId") String projectId,
            @Param("id") String id,
            @Param("lock") boolean lock);

    /**
     * 在项目和原主体范围查询相同提交键。
     *
     * @param projectId 项目隔离标识。
     * @param subjectId 真实主体标识。
     * @param key 幂等请求键。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<TaskEntity> byKey(
            @Param("projectId") String projectId,
            @Param("subjectId") String subjectId,
            @Param("key") String key);

    /**
     * 保存已经完成权限和预算预占的冻结任务。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int insert(@Param("projectId") String projectId, @Param("entity") TaskEntity entity);

    /**
     * 保持按项目行锁跳过竞争者及优先级排序的真实队列抢占。
     *
     * @param types 受控的types参数。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<TaskEntity> candidate(@Param("types") List<TaskType> types);

    /**
     * 为领取者选择匹配执行协议的一项候选任务。
     *
     * @param types 支持的类型。
     * @param payloadKind 可选的固定载荷类型。
     * @param exactKind 远程协议是否要求精确匹配载荷类型（包含空类型）。
     * @return 经队列排序和锁定的候选项。
     */
    Optional<TaskEntity> candidateForWorker(
            @Param("types") List<TaskType> types,
            @Param("payloadKind") String payloadKind,
            @Param("exactKind") boolean exactKind);

    /**
     * 保存已锁定且租约校验通过的单条任务观测。
     *
     * @param projectId 项目隔离标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int save(@Param("projectId") String projectId, @Param("entity") TaskEntity entity);

    /**
     * 写入业务层生成标识的无秘密状态事件。
     *
     * @param projectId 项目隔离标识。
     * @param eventId 业务层生成的审计标识。
     * @param entity 本服务数据库实体。
     * @return 受影响行数。
     */
    int event(
            @Param("projectId") String projectId,
            @Param("eventId") String eventId,
            @Param("entity") TaskEntity entity);

    /**
     * 按稳定顺序分页读取当前项目任务。
     *
     * @param projectId 项目隔离标识。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<TaskEntity> list(
            @Param("projectId") String projectId,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 统计当前项目真实任务数。
     *
     * @param projectId 项目隔离标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long count(@Param("projectId") String projectId);

    /**
     * 统计当前项目处于 PENDING、RUNNING 或 PAUSED 的任务数。
     *
     * @param projectId 项目隔离标识。
     * @return 在途任务数，没有数据时为 0。
     */
    long runningCount(@Param("projectId") String projectId);

    /**
     * 统计当前项目状态为 SUCCEEDED 的任务数。
     *
     * @param projectId 项目隔离标识。
     * @return 成功任务数，没有数据时为 0。
     */
    long succeededCount(@Param("projectId") String projectId);

    /**
     * 按 UTC 自然日聚合时间窗口内提交任务的完成与失败数。
     *
     * <p>开始时间包含、结束时间不包含，二者由服务层按 UTC 零点计算。
     *
     * @param projectId 项目隔离标识。
     * @param from 窗口开始时间（含）。
     * @param to 窗口结束时间（不含）。
     * @return 有任务的日期聚合结果，没有数据时为空列表。
     */
    List<TaskTrendProjection> trend(
            @Param("projectId") String projectId,
            @Param("from") OffsetDateTime from,
            @Param("to") OffsetDateTime to);

    /**
     * 统计当前项目待处理任务及最近一天结束的任务。
     *
     * @param projectId 已授权项目。
     * @return 项目任务统计。
     */
    ProjectTaskMetrics operations(@Param("projectId") String projectId);
}
