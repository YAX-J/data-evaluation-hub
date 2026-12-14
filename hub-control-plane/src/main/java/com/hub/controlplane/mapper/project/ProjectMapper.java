package com.hub.controlplane.mapper.project;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.controlplane.entity.project.ProjectAuditEntity;
import com.hub.controlplane.entity.project.ProjectEntity;
import com.hub.controlplane.entity.project.ProjectMemberEntity;
import com.hub.core.enums.ProjectRole;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Param;

/** ProjectMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface ProjectMapper extends BaseMapper<ProjectEntity> {

    /**
     * 查询当前项目中指定标识的实体。
     *
     * @param projectId 项目隔离标识。
     * @param lock 是否加事务行锁。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<ProjectEntity> find(@Param("projectId") String projectId, @Param("lock") boolean lock);

    /**
     * 只读授权在同一快照内查询项目及当前成员角色，写入仍需先锁定项目。
     *
     * @param projectId 项目标识。
     * @param subjectId 已认证主体。
     * @return 当前成员所属项目，无成员关系时为空。
     */
    Optional<ProjectEntity> findMemberProject(
            @Param("projectId") String projectId,
            @Param("subjectId") String subjectId);

    /**
     * 串行化同项目的配额申请，允许不增加总占用的同步结算并行。
     *
     * @param projectId 项目标识。
     * @return 已取得非键更新锁的项目。
     */
    Optional<ProjectEntity> lockForReservation(@Param("projectId") String projectId);

    /**
     * 阻止结算期间归档、变更成员或修改额度，调用方不得升级为项目写锁。
     *
     * @param projectId 项目标识。
     * @return 已取得键共享锁的项目。
     */
    Optional<ProjectEntity> lockForTokenSettlement(@Param("projectId") String projectId);

    /**
     * 按明确归属执行role数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param subjectId 真实主体标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    Optional<ProjectRole> role(
            @Param("projectId") String projectId,
            @Param("subjectId") String subjectId);

    /**
     * 按稳定排序读取当前项目的有界分页。
     *
     * @param subjectId 真实主体标识。
     * @param query 按字面量匹配的名称关键词。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<ProjectEntity> list(
            @Param("subjectId") String subjectId,
            @Param("query") String query,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 统计当前项目满足同样条件的记录数。
     *
     * @param subjectId 真实主体标识。
     * @param query 按字面量匹配的名称关键词。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long count(@Param("subjectId") String subjectId, @Param("query") String query);

    /**
     * 写入业务已完成校验并生成标识的实体。
     *
     * @param projectId 项目隔离标识。
     * @param name 资源名称。
     * @param description 资源说明。
     * @return 受影响行数。
     */
    int insert(
            @Param("projectId") String projectId,
            @Param("name") String name,
            @Param("description") String description);

    /**
     * 按明确归属执行update数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param name 资源名称。
     * @param description 资源说明。
     * @return 受影响行数。
     */
    int update(
            @Param("projectId") String projectId,
            @Param("name") String name,
            @Param("description") String description);

    /**
     * 按明确归属执行archive数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @return 受影响行数。
     */
    int archive(@Param("projectId") String projectId);

    /**
     * 按明确归属执行hasReservations数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    boolean hasReservations(@Param("projectId") String projectId);

    /**
     * 按明确归属执行hasSubjectReservations数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param subjectId 真实主体标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    boolean hasSubjectReservations(
            @Param("projectId") String projectId,
            @Param("subjectId") String subjectId);

    /**
     * 按明确归属执行addMember数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param subjectId 真实主体标识。
     * @param role 项目角色。
     * @return 受影响行数。
     */
    int addMember(
            @Param("projectId") String projectId,
            @Param("subjectId") String subjectId,
            @Param("role") ProjectRole role);

    /**
     * 按明确归属执行changeRole数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param subjectId 真实主体标识。
     * @param role 项目角色。
     * @return 受影响行数。
     */
    int changeRole(
            @Param("projectId") String projectId,
            @Param("subjectId") String subjectId,
            @Param("role") ProjectRole role);

    /**
     * 按明确归属执行removeMember数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param subjectId 真实主体标识。
     * @return 受影响行数。
     */
    int removeMember(@Param("projectId") String projectId, @Param("subjectId") String subjectId);

    /**
     * 按明确归属执行adminCount数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long adminCount(@Param("projectId") String projectId);

    /**
     * 按明确归属执行members数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<ProjectMemberEntity> members(
            @Param("projectId") String projectId,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 按明确归属执行memberCount数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long memberCount(@Param("projectId") String projectId);

    /**
     * 按明确归属执行audit数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param eventId 业务层生成的审计标识。
     * @param subjectId 真实主体标识。
     * @param action 受控审计操作。
     * @param resourceId 审计资源。
     * @return 受影响行数。
     */
    int audit(
            @Param("projectId") String projectId,
            @Param("eventId") String eventId,
            @Param("subjectId") String subjectId,
            @Param("action") String action,
            @Param("resourceId") String resourceId);

    /**
     * 按明确归属执行audits数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @param limit 有界页大小。
     * @param offset 稳定排序偏移。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    List<ProjectAuditEntity> audits(
            @Param("projectId") String projectId,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 按明确归属执行auditCount数据库操作。
     *
     * @param projectId 项目隔离标识。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    long auditCount(@Param("projectId") String projectId);
}
